# Capture UI direction

Reference directories consulted:
- https://mobbin.com/explore/mobile/flows/recording-audio-video
- https://screensdesign.com/explore/screens/audio-recorder/
- https://developer.android.com/develop/ui/compose/designsystems/material3

The design uses standard recorder patterns: one prominent recording control,
a large elapsed-time display, a clearly separate live-upload opt-in, and three
stable destinations (capture, library, connection). This is an original Compose
layout, not a copy of a paid reference screen. Public directory/search descriptions
were consulted; no claim of inspecting gated Mobbin flows is intended.

The receiving-space card is the default connection entry. Direct Mac pairing is
collapsed. ASR/provider settings are removed from the phone connection page;
speaker selection and transcript editing are removed from the capture flow.
Local capture remains available without a connection. Live capture requires an
explicit switch and preserves audio locally. Destination is displayed before
manual upload and frozen in encrypted per-recording credentials for retries.

Outstanding validation: offline catch-up, accessibility labels for all controls,
long titles and smaller-screen layout, import/export and playback refinements.
