# Nuvio Plus — publishing a release

Merging pull requests into `custom-subtitles` (or `plus-beta`) **never publishes**. Pull requests
are built and checked before merging by *Nuvio Plus checks*. So a series of merges (for example
the pull requests of one build) cannot release a partial build, and no run has to be cancelled by
hand.

## Publishing

1. Merge every pull request of the build into `custom-subtitles` (with `nuvio-plus/checks`, `nuvio-plus/review`, and `Lint` green).
2. Start the release by hand: Actions → *Build Custom APK* → *Run workflow*, branch
   `custom-subtitles`, and `release_commit` = the full commit of the branch head. Any other value, or a branch that moved on meanwhile, publishes nothing.
   Right before release signing and right before publishing, the run reads the branch head from
   GitHub again: if the branch moved meanwhile, that commit is neither signed nor published.
3. The run builds all release ABIs, runs every check and the review gate (the head must be a tested
   pull request merged by the owner), then waits once for the owner's approval of release signing
   (`plus-release`).
4. The signed APKs are verified (`release-verify`) and installed as an update on an Android 14
   (`API 34`) emulator from the latest published release, with the app's own update check and data
   kept (`release-upgrade`).
5. Once verified, `publish` makes the `custom-N` release automatically.

For signed upgrade evidence before publishing, select `validation_only` when starting the
workflow. Use the current branch head and obtain the signing approval as usual. The run verifies
the signed APKs and exercises the emulator upgrade check, preserving the reports in Actions while
skipping publication.

Nothing above is skipped for a rescue build (`rollback.md`).

A failed run (a failed check, a wrong `release_commit`, a moved branch) makes no GitHub release: its
report is in the run's summary and in the `nuvio-plus-failure-report` artifact with the logs.

| Event | Checks | Review gate | Release signing | Update tests | Published |
|---|---|---|---|---|---|
| Pull request (`plus-ci.yml`) | yes (`arm64-v8a`, no emulator) | yes (records) | no | compat check only | never |
| Run by hand, head and `validation_only` | yes (all ABIs + emulator) | yes | after approval | yes (API 34) | never |
| Run by hand, `release_commit` = head | yes (all ABIs + emulator) | yes | after approval | yes (API 34) | after upgrade passes |
| Run by hand, anything else | yes | yes | no (fails) | no | never |
