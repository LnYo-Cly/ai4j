class Ai4j < Formula
  desc "AI4J CLI & OpenTUI — Java AI Agent Terminal Workbench"
  homepage "https://github.com/LnYo-Cly/ai4j"
  version "0.1.0"
  license "Apache-2.0"

  url "https://github.com/LnYo-Cly/ai4j/releases/download/studio-v#{version}/ai4j-cli.jar"
  sha256 "REPLACE_WITH_AI4J_CLI_JAR_SHA256"

  resource "tui" do
    on_macos do
      on_arm do
        url "https://github.com/LnYo-Cly/ai4j/releases/download/studio-v0.1.0/ai4j-tui-darwin-arm64"
        sha256 "REPLACE_WITH_AI4J_TUI_DARWIN_ARM64_SHA256"
      end
    end
    on_linux do
      on_intel do
        url "https://github.com/LnYo-Cly/ai4j/releases/download/studio-v0.1.0/ai4j-tui-linux-x64"
        sha256 "REPLACE_WITH_AI4J_TUI_LINUX_X64_SHA256"
      end
    end
  end

  depends_on "openjdk"

  def install
    libexec.install "ai4j-cli.jar"
    if resources.any? { |r| r.name == "tui" }
      resource("tui").stage do
        tui_src = Dir["ai4j-tui-*"].first
        libexec.install tui_src => "ai4j-tui" if tui_src
      end
    end

    (bin/"ai4j").write <<~EOS
      #!/bin/bash
      export AI4J_CLI_JAR="#{libexec}/ai4j-cli.jar"
      if [[ $# -eq 0 || "$1" == "tui" ]] && [[ -x "#{libexec}/ai4j-tui" ]]; then
        [[ "$1" == "tui" ]] && shift
        exec "#{libexec}/ai4j-tui" "$@"
      fi
      exec "#{Formula["openjdk"].opt_bin}/java" -Dfile.encoding=UTF-8 -jar "#{libexec}/ai4j-cli.jar" "$@"
    EOS
    chmod 0755, bin/"ai4j"
  end

  test do
    assert_match "ai4j", shell_output("#{bin}/ai4j --help 2>&1")
  end
end
