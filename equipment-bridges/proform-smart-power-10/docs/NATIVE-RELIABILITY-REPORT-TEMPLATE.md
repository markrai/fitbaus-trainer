# NR.6 physical qualification report (copy outside Git)

Overall result: NOT RUN

| Identity | Value |
| --- | --- |
| Source commit | |
| Built APK SHA-256 | |
| Installed APK SHA-256 | |
| Package / version / signer verified | |
| Console build / API / ABI | |
| CI run and result | |
| Preinstall snapshot / archive | |
| Start / midpoint / end snapshots | |
| ADB transport and evidence gaps | |
| Start / end timestamps and elapsed uptime | |
| Operator | |

## Cases

Allowed outcomes: NOT RUN, PASS, PARTIAL, FAIL. Do not prefill PASS.

| Case | Result | Repetitions / observation | Evidence |
| --- | --- | --- | --- |
| C01 bridge startup | NOT RUN | | |
| C02 HID lifecycle | NOT RUN | | |
| C03 ownership / fallback | NOT RUN | | |
| C04 media / rendering | NOT RUN | | |
| C05 Ghoul Run performance | NOT RUN | | |
| C06 short outage | NOT RUN | | |
| C07 long outage | NOT RUN | | |
| C08 pause / seek / speed / track | NOT RUN | | |
| C09 exhaustion / cancellation | NOT RUN | | |
| C10 Roku / floating | NOT RUN | | |
| C11 infrastructure / LOBO | NOT RUN | | |
| C12 independent Android | NOT RUN | | |
| C13 storage warnings / inventory | NOT RUN | | |
| C14 autonomous core removal | NOT RUN | | |
| C15 regression | NOT RUN | | |
| NR.6D endurance | NOT RUN | | |

## Evidence comparison

| Metric | Start | Midpoint | End | Notes |
| --- | --- | --- | --- | --- |
| Internal available bytes | | | | |
| Android low-storage flag | | | | |
| system_server PID / uptime | | | | |
| App PID / expected restart | | | | |
| Tombstone hashes / changed slots | | | | |
| Staging cores | | | | |
| Retained cores | | | | |
| Cleanup removals / failures | | | | |
| Playback session / position / speed | | | | |

Endurance uptime:
Audiobook playback duration:
Game/controller duration:
Known evidence gaps:
New native crash signatures:
Unexpected changes / deletion:
Performance baseline and comparison:
Remaining vendor limitations:
Release decision and rationale:

Keep raw snapshots, memory dumps, addresses, account data and credentials
private. Only a redacted summary should enter Git if needed.
