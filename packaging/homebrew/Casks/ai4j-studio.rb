cask "ai4j-studio" do
  version "0.1.1"
  sha256 "45c9322822b14623fca3bdacf2d5f9ee33a8c8e3d6d43180ffcd1c1994658791"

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
