# Security

Do not include deployment tokens, signing keys, private certificates, phone authorization files, Tailscale state, approval codes or complete runtime logs in public issues.

For a suspected vulnerability, use this repository's GitHub private vulnerability reporting feature. If unavailable, ask the maintainer for a private reporting channel without posting exploit details or credentials publicly.

Home Glow is a personal-project reference implementation, not an independently audited security product. Authentication protects the application API. Host operating-system access, Tailscale account security, device permissions and physical hardware compatibility need separate review.

Published screenshots are interface examples; no public demo connects to the maintainer's actual lights. Generated deployment files belong in the ignored `.runtime/` directory.
