# Homebrew Tap Templates (`LnYo-Cly/homebrew-tap`)

Copy `Formula/ai4j.rb` and `Casks/ai4j-studio.rb` into a public GitHub repository named `LnYo-Cly/homebrew-tap`, replacing the `REPLACE_WITH_*_SHA256` placeholders with values from `SHA256SUMS.txt` on the corresponding `studio-v*` GitHub Release.

Once published, macOS users can install with:

```bash
brew install LnYo-Cly/tap/ai4j
brew install --cask LnYo-Cly/tap/ai4j-studio
```
