# Android UI design review

For each user-visible Android change, request an independent design review using a subagent started with no inherited conversation. Give the reviewer the product task and current evidence. Ask for concrete improvements and severity. After each implementation round, send fresh Android emulator screenshots or interaction evidence to that reviewer and address findings within the task scope.

For this workspace, the review skills are installed under the generated task directory at work/design-review/skills/design-review and work/design-review/skills/design-tokens. If unavailable in another checkout, use the same review workflow with the existing Compose design tokens and Android emulator.

Review visual hierarchy, text baselines, optical centering, consistency of the layout grid, target sizes, and accessibility. Include the relevant interaction states, small screens, larger system fonts, and long content. Verify the final row is reachable when an action floats over a list. Only report the states actually captured or exercised.
