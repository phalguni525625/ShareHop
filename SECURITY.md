# Security Policy

ShareHop handles network credentials and file contents, so we take reports seriously.
This software has **not** had an independent security review. Do not rely on it for sensitive data until it has.

## Reporting a vulnerability
Please **do not open a public issue**. Use GitHub's private vulnerability reporting
("Security" tab → "Report a vulnerability") on the published repository, or email the maintainers at
`<security contact — set before first release>`. Include affected version, steps to reproduce and impact.
We aim to acknowledge reports within 7 days.

## Design commitments (to be verified by review/testing)
- Passwords encrypted with an Android Keystore key (AES-256-GCM); never logged; excluded from backups (`allowBackup=false`).
- No analytics/telemetry/ads/accounts. Network use is limited to the SMB servers the user configures.
- SMB1 is not supported. Kerberos is not supported. TLS is not involved in SMB; SMB3 encryption can be required per server.
- Archive extraction rejects path traversal and bounds entry count/size. Symlinks are never followed or copied.
- Never expose an SMB server directly to the internet; use a VPN.

## Known limitations
See `PROJECT_STATUS.md` ("Security review status").

## Data-safety notes (see docs/ARCHITECTURE.md "Safe writes")
- Overwriting on Android document providers is a three-step swap with rollback, not an atomic operation; if a provider cannot rename, the overwrite is refused before any data moves.
- Temporary files use the `.sharehop-part` / `.sharehop-old-` markers so user files are never mistaken for them.
