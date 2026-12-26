# Parent Care

A talking photo frame that helps ageing parents and their children who live away stay close. It shows family photos, asks the parent one small question a day, and carries the answer to the children in the parent's own voice.

**Status:** the first version works end to end on an emulated Android tablet, against a server that runs on one computer. Browser voice notes and family photos work. It has not been tried in a real home, on a real tablet, or on an iPhone. Everything it does, and what is still untested, is in [HOME_REPO.md](HOME_REPO.md).

For the current state, decisions and next steps, read [HOME_REPO.md](HOME_REPO.md). It is updated with every push.

## After cloning

Run this once, so the checks that keep `HOME_REPO.md` current are switched on:

```bash
git config core.hooksPath .githooks
```

Claude Code sessions opened in this repo do it automatically.

## Run it

```bash
./scripts/test.sh          # server tests, rules tests and an Android build
./scripts/start.sh         # the server, plus a family page link and pairing code
./scripts/start.sh --demo  # same, with clearly made-up demo content
```

The server needs only Node 24 or newer. The Android build and the tablet install need a JDK 17+ and the Android SDK 35; `scripts/test.sh` says what it skipped and why if they are missing.
