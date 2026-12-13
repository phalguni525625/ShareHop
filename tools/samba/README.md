# Test SMB server

Preferred (verified in the authoring sandbox with Samba 4.19.5 + SMBJ 0.13.0 and 0.15.0):
```bash
sudo apt-get install -y samba
tools/samba/with-samba.sh ./gradlew :smb:test          # starts smbd on 127.0.0.1:1445, runs the command, stops smbd
```
`SMB_TEST_REQUIRED=1` is set by the script, so a missing server FAILS the run instead of skipping the integration tests.

Alternative (Docker image **not verified**): `docker compose -f tools/samba/docker-compose.yml up -d`, then export
`SMB_TEST_HOST=127.0.0.1 SMB_TEST_PORT=1445 SMB_TEST_SHARE=test SMB_TEST_USER=tester SMB_TEST_PASS=testpass SMB_TEST_RO_SHARE=ro`.

All credentials are throw-away values for a disposable server. Never use real credentials in CI.
