# YouTube Music listening history

Sync is on by default when signed in to YouTube Music. To turn it off, disable **Sync listening to YouTube Music** under **Statistics** on desktop or **Listen History** on iOS. On Android, reporting follows the existing **Pause listen history** and history-duration settings. Explicitly disabled settings stay off.

ArchiveTune sends a playback/history ping once YouTube accepts it, plus progress pings about every 15 seconds and when a qualifying playback session pauses or ends. The two requests use the same playback nonce and the watch-time updates include only measured forward playback ranges. Paused, buffering, and local-file playback are not submitted. On desktop, the party-listening preference is also respected. The app does not upload old local history or synthesize unplayed time.

The tracking URLs are returned by YouTube Music and may be absent. History integration is best-effort; neither a successful HTTP response nor an entry in Watch History proves that YouTube included the playback in Recap. For manual verification, use a test account with Watch History enabled, play an online track for at least 30 seconds, pause, and check YouTube Music History. Confirm no history submissions occur when signed out, when the setting is disabled, or for local files. Don't log account cookies or signed tracking URLs when debugging.
