# Low battery during process death

Recovery is checked when monitoring actually resumes, not while the process is dead.
On Android 9+ an unplugged system low snapshot can start one alarm if monitoring
previously observed a non-low state in the same boot and enabled session. A real
LOW consumes that evidence before starting an alarm. Plugging in while still low
does not establish a new healthy observation. Neither the percentage nor the
enabled setting alone is sufficient.

No synthetic repeat is attempted after reboot, from an unknown initial low, or
from a previously consumed checkpoint. If a whole recharge/discharge cycle went
unobserved after a dismissed low, the app cannot distinguish it from that same
low and stays silent. The checkpoint is consumed before playback: process death
between those operations can lose an alarm rather than replay one. With damaged
storage, synthetic claims fail closed on I/O errors; genuine system LOW events
still take priority. If both removing and invalidating old evidence fail, and
storage recovers after another process death, perfect deduplication is impossible.

## Emulator checks

Set `ANDROID_SERIAL` to an explicit emulator. Run
`bash .github/scripts/run-process-death-e2e.sh MODE`:

| Mode | Threshold relative to ordinary process kill | Expected |
| --- | --- | --- |
| `after-restart` (default) | After replacement receiver registers | One new alarm |
| `during-gap` | While no app PID exists | Replacement detects the missed low and posts a notification |
| `acknowledged` | Already reached and dismissed before death | No new alarm |
| `plugged-during-gap` | Reached and then plugged in while no PID exists | No alarm while plugged in |

These checks kill the debug app's normal PID, not the package with force-stop.
They verify Android handling/notification state, not audible output on a phone.
