# Home: Parent Care

The one page to read before working on this repo. It says what we are building, where things stand and what comes next. It must change in the same push as the work it describes.

## Current status

**Phase:** building stage 1. The design and the implementation plan are committed; app code is being written.

**In the repo today:** this page, the README, the checks that keep this page current, and the design and plan under `docs/`.

## What we are building

A tablet that sits in a parent's home like a photo frame. Their children, who live in another city or country, use a web page.

First version:

- Family photos on screen.
- One spoken question a day. The parent presses a button and answers, and the children get the recording.
- Voice notes back from the children, played on the tablet.
- Medicine reminders with a big "Done" button. "Done" means the button was pressed, not that the medicine was taken.
- A clear mute, and a consent screen for the parent.
- Counts of questions played, questions answered and clips played.

Later, if parents keep using it: video call button, pill count, an "all good?" check, an SOS button that calls the family.

Not building: copies of a child's voice, health advice, any promise of emergency rescue.

## Proposed technical design

Recommended after research. The owners have not confirmed it yet.

| Part | Choice | Why |
|---|---|---|
| Parent's tablet | Native Android app in Kotlin | Reminders must ring offline and return after a restart |
| Children's side | Web page, with email links as the fallback | iPhone web notifications only work once the page is on the Home Screen |
| Data and audio | Supabase, Mumbai region | Private storage with links that expire |
| Speech | Questions voiced once and stored on the tablet | The first version needs no live speech recognition or language model |

Rules that follow from it:

- Save recordings on the tablet first, upload later. A WiFi drop must not look like a parent who stopped answering.
- Record only after the parent presses the button.
- Android alarms are cleared at shutdown, so set them again after boot. `setAlarmClock()` needs an exact-alarm permission.

## Open questions

- Which language comes first?
- Which tablet model do we test on? Some tablets shut down background apps, which would silence reminders.
- Does the daily question use a neutral voice or the child's own recording?

## Next steps

1. Owners answer the open questions: language, voice, tablet model, and one or two parents per home.
2. Build the offline core first: schedules, missed reminders, consent, the recording outbox. In progress.
3. Then alarms, recording and the screens; test on the chosen tablet.

## How to run it

Nothing to run yet. When there is, put the exact commands here for setup, running and testing.

## Daily log

Newest first. One entry per day, with a line for each push: what changed, why, and anything left broken or unfinished.

### 2026-12-26

- Added `docs/design.md` (scope, the append-only event log, alarm and consent decisions, failure table) and `docs/plan.md` (13 test-first tasks from toolchain to screens). No app code yet, so there is nothing to build or run.

### 2026-12-25

- Created the repo with this page, the README and the checks that keep this page current.

## File map

Written by `scripts/home-repo.sh`. Do not edit by hand.

<!-- AUTO:START -->
```text
.claude/settings.json
.gitattributes
.githooks/pre-commit
.githooks/pre-push
.github/workflows/home-repo.yml
.gitignore
CLAUDE.md
HOME_REPO.md
README.md
docs/design.md
docs/plan.md
scripts/home-repo.sh
```
<!-- AUTO:END -->
