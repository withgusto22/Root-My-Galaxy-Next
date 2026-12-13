# S921W DZH3 app integration

This branch is a dedicated app port for the single verified Galaxy S24 target. The companion exploit
repository remains the source of truth for the exploit assets and the proven shell sequence.

## Pinned target

The app allow-list is in `S921WTarget.kt`. It rejects any model, fingerprint, build ID, Android
release/API, kernel release, KMI, or ABI that differs from the verified S921W DZH3 device. A matching
KMI alone is not sufficient.

## Pinned artifacts

`app/build.gradle.kts` downloads these three files from the companion repository at commit
`b648deb659930294f35a84a39c5df25592d3c97b`, verifies their recorded MD5 values, and packages them
under `assets/s921w/`:

| Asset | Packaged name | MD5 |
|---|---|---|
| `backups/cve-e1q-101-stable.sutemp.so` | `cve-e1q-102-stable.so` | `0d241f8374a99edcbc88eb783b37e5f6` |
| `backups/cve-2026-43499-root.sutemp` | `cve-2026-43499-root2` | `c9dd4c0cd7cfad24d2bcfa07d40621a7` |
| `kernelsu/ksud-e3q-S9280ZCS6DZF2-kdp` | `ksud-candB` | `939a2f454946baf9de4409d16c5a2180` |

The alternate `ksud-e3q-S928USQS6DZF2-kdp` must never be substituted.

## Required runtime sequence

The generic app's native helper and its `--late-load` mode are not interchangeable with this
target's helper/loader sequence. The dedicated runner must use the S24 helper binary with its
`-c` command interface and must preserve the system-binary bind-mount workaround for Samsung DEFEX.
It must load with `--allow-shell --ephemeral --kmi android14-6.1`, then independently verify the
module and `su -c id`.

The original host procedure can span as many as eight device boots, waits until boot uptime is at
least 130 seconds, and makes up to ten bounded exploit attempts per boot (with an early reboot after
three dead attempts). An on-device implementation therefore needs a persisted, one-shot run state,
a boot receiver/foreground service that resumes only while explicitly armed, and a reconnectable
paired wireless-ADB shell transport. It must not launch merely because the app opens.

## Current branch status

- [x] Dedicated working branch created.
- [x] Strict device/build allow-list and unit tests added.
- [x] Exact three artifacts pinned to a source commit and checked during the build.
- [x] Branch-specific debug-build workflow added.
- [ ] Dedicated S921W runtime runner and reboot-resume state machine.
- [ ] Simplified single-screen UI with an explicit start/confirmation action.
- [ ] CI build/test result reviewed.
- [ ] No-device execution audit completed.

No exploit, reboot, flash, or other device operation is performed by repository build work.
