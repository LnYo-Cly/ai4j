class Ai4j < Formula
  desc "AI4J CLI & TUI — Java AI Agent Terminal Workbench"
  homepage "https://github.com/LnYo-Cly/ai4j"
  version "0.1.0"
  license "Apache-2.0"

  url "https://github.com/LnYo-Cly/ai4j/releases/download/studio-v#{version}/ai4j-cli.jar"
  sha256 "9e70c1ea50f7a6f1e539363a887c5359c7f481f3b407ae6db749395160721c29"

  depends_on "openjdk"

  def install
    libexec.install "ai4j-cli.jar"

    (bin/"ai4j").write <<~EOS
      #!/bin/bash
      export AI4J_CLI_JAR="#{libexec}/ai4j-cli.jar"
      if [[ $# -eq 0 ]]; then
        exec "#{Formula["openjdk"].opt_bin}/java" -Dfile.encoding=UTF-8 -jar "#{libexec}/ai4j-cli.jar" tui
      fi
      exec "#{Formula["openjdk"].opt_bin}/java" -Dfile.encoding=UTF-8 -jar "#{libexec}/ai4j-cli.jar" "$@"
    EOS
    chmod 0755, bin/"ai4j"
  end

  test do
    assert_match "ai4j", shell_output("#{bin}/ai4j --help 2>&1")
  end
end
