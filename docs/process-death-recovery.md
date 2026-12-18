# Low battery during process death

Recovery runs when monitoring actually resumes, not while the process is dead.
On Android 9+ an enabled, unplugged system LOW snapshot can claim a low episode.
A real LOW broadcast and snapshot share an episode ID. The in-memory claim survives
receiver re-registration; a delayed broadcast cannot start a second output.

The same-boot checkpoint distinguishes:

* **Pending:** no output confirmed yet. A failed initial delivery may be retried.
* **Active:** a real output started but there was no dismissal or charging event.
  A replacement process may attempt to resume it **once**, using the same ID.
  It consumes that recovery before starting outputs, so if the recovery fails or
  is interrupted again, it does not cause a restart loop.
* **Delivered:** terminal, including legacy records. Successful user dismissal
  from either surface, or charging while the episode is active, ends recovery.
  Charging before any output does not count as dismissal. Healthy battery and
  an explicit disable/enable cycle allow a new episode.

A different boot does not reuse an old ID. A new qualifying LOW after a reboot
is assessed separately. Unknown boot counts disable snapshot recovery. Storage
errors and death during a checkpoint write limit deduplication: e.g. killing the
process before the off-main dismissal write lands can leave a replayable record.
No guarantee is made while Android prevents monitoring from restarting.

## Emulator checks

Set `ANDROID_SERIAL` to an explicit emulator. Run
`bash .github/scripts/run-process-death-e2e.sh MODE`:

| Mode | Threshold relative to ordinary process kill | Expected |
| --- | --- | --- |
| `after-restart` (default) | After replacement receiver registers | One new alarm |
| `during-gap` | While no app PID exists | Replacement detects the missed low and posts a notification |
| `interrupted` | Active Android alarm player, killed before dismissal | One resumed signal and active alarm audio in the replacement PID |
| `acknowledged` | Already reached and dismissed before death | No new alarm |
| `plugged-during-gap` | Reached and then plugged in while no PID exists | No alarm while plugged in |

These checks kill the debug app's normal PID, not the package with force-stop.
The interrupted mode checks Android audio player state (`dumpsys audio`, with PID,
`state:started` and `USAGE_ALARM`) on a compatible emulator, not physical speaker
volume or whether a person heard the alarm. Run this mode manually: it is not
part of the existing smoke or full CI matrix until the hosted emulator audio
dump format has been verified.
