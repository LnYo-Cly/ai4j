# Homebrew Formula template for AI4J CLI & Native TUI
# Publish to a tap repository (e.g., homebrew-ai4j/Formula/ai4j.rb) and update
# version + sha256 values from SHA256SUMS.txt on each GitHub Release.
class Ai4j < Formula
  desc "AI4J Studio CLI & Native Terminal Workbench for Java AI engineering"
  homepage "https://github.com/lnyo-cly/ai4j-sdk"
  version "1.0.0"
  license "Apache-2.0"

  url "https://github.com/lnyo-cly/ai4j-sdk/releases/download/v#{version}/ai4j-cli.jar"
  sha256 "0000000000000000000000000000000000000000000000000000000000000000"

  depends_on "openjdk@17"

  on_macos do
    on_arm do
      resource "ai4j-tui" do
        url "https://github.com/lnyo-cly/ai4j-sdk/releases/download/v1.0.0/ai4j-tui-darwin-arm64"
        sha256 "0000000000000000000000000000000000000000000000000000000000000000"
      end
    end

    on_intel do
      resource "ai4j-tui" do
        url "https://github.com/lnyo-cly/ai4j-sdk/releases/download/v1.0.0/ai4j-tui-darwin-x64"
        sha256 "0000000000000000000000000000000000000000000000000000000000000000"
      end
    end
  end

  on_linux do
    on_intel do
      resource "ai4j-tui" do
        url "https://github.com/lnyo-cly/ai4j-sdk/releases/download/v1.0.0/ai4j-tui-linux-x64"
        sha256 "0000000000000000000000000000000000000000000000000000000000000000"
      end
    end

    on_arm do
      resource "ai4j-tui" do
        url "https://github.com/lnyo-cly/ai4j-sdk/releases/download/v1.0.0/ai4j-tui-linux-arm64"
        sha256 "0000000000000000000000000000000000000000000000000000000000000000"
      end
    end
  end

  def install
    libexec.install "ai4j-cli.jar"

    if resource?("ai4j-tui")
      resource("ai4j-tui").stage do
        tui_bin = Dir["ai4j-tui-*"].first
        bin.install tui_bin => "ai4j-tui" if tui_bin
      end
    end

    java_home = Formula["openjdk@17"].opt_libexec
    java_home = java_home/"openjdk.jdk/Contents/Home" if OS.mac?

    (bin/"ai4j").write <<~EOS
      #!/usr/bin/env bash
      set -euo pipefail
      if [[ "${1:-}" == "tui" && -x "#{bin}/ai4j-tui" ]]; then
        shift
        exec "#{bin}/ai4j-tui" "$@"
      fi
      export JAVA_HOME="${JAVA_HOME:-#{java_home}}"
      exec "${JAVA_HOME}/bin/java" -Dfile.encoding=UTF-8 -jar "#{libexec}/ai4j-cli.jar" "$@"
    EOS
    chmod 0755, bin/"ai4j"
  end

  test do
    output = shell_output("#{bin}/ai4j --version")
    assert_match(/ai4j/i, output)
  end
end
