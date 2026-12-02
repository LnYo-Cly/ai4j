cask "ai4j-studio" do
  version "0.1.0"
  sha256 "6ccb116ceae1f231f8c799438ebbc30af8fb1faaea7d0cccb7807e9b765f4bbc"

  url "https://github.com/LnYo-Cly/ai4j/releases/download/studio-v#{version}/AI4J.Studio_#{version}_aarch64.dmg",
      verified: "github.com/LnYo-Cly/ai4j/"
  name "AI4J Studio"
  desc "Zero-dependency Java AI Agent Desktop Workbench with bundled JDK 25 LTS"
  homepage "https://github.com/LnYo-Cly/ai4j"

  app "AI4J Studio.app"

  zap trash: [
    "~/.ai4j/desktop-sidecar.log",
    "~/Library/Application Support/io.github.lnyocly.ai4j.desktop",
    "~/Library/Caches/io.github.lnyocly.ai4j.desktop",
  ]
end
