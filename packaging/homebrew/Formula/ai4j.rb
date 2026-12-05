class Ai4j < Formula
  desc "AI4J CLI & TUI — Java AI Agent Terminal Workbench"
  homepage "https://github.com/LnYo-Cly/ai4j"
  version "0.1.1"
  license "Apache-2.0"

  url "https://github.com/LnYo-Cly/ai4j/releases/download/studio-v#{version}/ai4j-cli.jar"
  sha256 "a1a4d1a71cb97bff48146b0bb30e2933cc0641628146267f084554101a08bd52"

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
