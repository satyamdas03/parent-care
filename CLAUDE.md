# Working in this repo

Read `HOME_REPO.md` first. A scheduled assistant and both owners rely on it to know the state of the project.

## Keep HOME_REPO.md in step

Any commit that changes the project also updates `HOME_REPO.md`:

- Add a line under today's date in **Daily log**: what changed, why, and what is unfinished or broken.
- Correct every other section the change makes untrue, especially **Current status**, **Next steps**, **Open questions** and **How to run it**.
- Record only what is true now. Say "not tested" when it was not tested.
- Leave the **File map** alone. The commit hook writes it.

The push is refused if the project changed and the written part of the page did not. Fix the page; do not skip the hook.

If a merge conflicts inside the file map, run `bash scripts/home-repo.sh refresh`. In the daily log, keep both sides.

## This repo is public

Never commit secrets, recordings, family details, the plan PDF or the call transcript. Leave pricing and business strategy out of `HOME_REPO.md` too. Private files are listed in `.gitignore`.
