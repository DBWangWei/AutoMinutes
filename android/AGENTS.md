# Android UI design review

For every user-visible implementation round, spawn a NEW independent reviewer with `fork_turns="none"`. Do not pass the conversation, prior review conclusions, or the implementer's claims of quality. Supply only the current product brief, concept reference, current build/evidence, and scoped inspection task.

The reviewer MUST read and follow [the review protocol](../.design/REVIEW_PROTOCOL.md), the relevant DESIGN_BRIEF.md, and the installed design-review and design-tokens SKILL.md files identified there. Adapt these web-oriented skills to Android/Compose using the emulator and existing tokens; do not invent extra product features or require browser-only workflows.

For recording/transcript work, use [the current brief](../.design/recording-transcripts/DESIGN_BRIEF.md). Update this brief when the user changes requirements; never substitute accumulated chat history for a clean brief.

Review actual running UI, including fresh screenshots after each implementation round. Inspect hierarchy, redundant/conflicting actions, grid, baselines, optical alignment, typography, spacing, touch targets, accessibility, state transitions, long content, small screens, and large system fonts. Preserve the product's simple audio intake and reading purpose. Record actual evidence and untested limitations. Fix blocking findings and repeat independent review before reporting the changed pages as accepted.
