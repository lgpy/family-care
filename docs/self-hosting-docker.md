# Self-hosting on your own Docker host

Run Supabase and PowerSync on your own server and connect the public APK to it.

> **Tested locally with disposable data only.** Public DNS/HTTPS, TLS on a
> physical phone, and use with real health data are not verified. There is no
> server push (D37); reminders and alarms on the phone still work.

## Choose a path

| Path | Good for | What you take on |
|---|---|---|
| [Your own cloud accounts](self-hosting.md) | Least maintenance | Supabase and PowerSync accounts, dashboard setup, provider limits |
| **Your own Docker host** | Most control | DNS/TLS, SMTP, keys, backups, monitoring, upgrades and restore drills |

## Where to go

The [operator guide](../ops/selfhosted/README.md) has the commands and details:

- [What works and what does not](../ops/selfhosted/README.md#what-works)
- [Try it locally](../ops/selfhosted/README.md#disposable-local-quick-start)
- [Before real use](../ops/selfhosted/README.md#production-gate)
- [Backup](../ops/selfhosted/README.md#backup) and [restore](../ops/selfhosted/README.md#restore)
- [Monitoring and upgrades](../ops/selfhosted/README.md#monitoring-and-upgrades)

## Limits to know before you start

- **No server safety net.** There is no server push (D37). Under
  `primary_with_escalation` only the primary caregiver is reminded first; if
  they miss a dose, nobody else is alerted yet. A check by the other phones is
  planned, not built. Choosing `all_caregivers` reminds every caregiver today.
- **No provider backups.** You run them, store them off-site and test restores.
- **No high availability.** While the server is down, phones keep working offline
  but do not sync.
- **Migrations only go forward.** Rolling back means restoring a backup and using
  the matching APK.
- **Phones need a trusted certificate.** The app accepts plain HTTP only for
  `localhost`, `127.0.0.1` and `10.0.2.2`. Self-signed certificates are untested.
