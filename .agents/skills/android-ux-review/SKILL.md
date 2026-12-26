---
name: android-ux-review
description: "Use when designing or reviewing a WhatsYap screen, sheet, dialog or flow: visual hierarchy, generic AI look, clutter, hidden options, wording, feedback, one-handed use. Judges real screenshots."
---

# UX and visual review

Answers one question: can a hurried person do what they came for, on this screen, without thinking? For component specs and exact values use `m3-expressive`. For semantics, contrast and insets use `android-accessibility-adaptive-ui`. Get the screenshots with `android-run-and-break`.

Judge pictures of the running app, not code. If you have no screenshot, the verdict is `UNVERIFIED`.

## Before designing

Write five lines. If you can't, ask the user.

```text
Who is here and what did they just do:
The one thing they need to see:
The one thing they most likely tap:
What can wait behind a tap:
How they leave, and what is kept when they come back:
```

Then look at the two nearest existing screens and reuse their spacing, components and words. If the user's request conflicts with this skill, the request wins.

## 1. Hierarchy

- Shrink the screenshot to about a quarter size, or squint. The first thing you notice must be line 2 or 3 above. If several things tie, demote all but one.
- One filled or otherwise loudest action per screen. Others are tonal, outlined, text, or in a menu.
- Header height, greetings and counters earn their space only if someone acts on them.
- In a chat app the content is the messages. Controls stay quiet until needed.

## 2. The generic look

Each item is fine when it does a job. Remove it when you can't name the job.

| Sign | Do instead |
|---|---|
| Card inside a card, or every row in its own card | One surface. Group with spacing, alignment and type |
| Icon in a tinted circle beside every line | Keep icons people recognise faster than the word |
| Gradient, blob, glass or glow behind content | Theme surface colours |
| Same large corner radius on everything | Radius by role, `inner = outer - padding` |
| Chips and badges as decoration | A chip filters or selects, a badge counts something new |
| Statistics, streaks, tips or welcome text nobody asked for | Delete |
| Subtitle that repeats the title | Delete |
| Motion on everything | Motion only for a state change, a spatial move, or feedback |

Colours come from the active theme roles, never hard-coded. WhatsYap has light, AMOLED and Noir Gold themes, so check each one that the change touches. The web examples in `visual-design-foundations`, `interaction-design` and `mobile-android-design` show technique, not our look: don't copy their palette, fonts or card layouts.

Never copy WhatsApp's icons, artwork, sounds or branding (see the DMCA rule in `AGENTS.md`).

## 3. Less at once

- Show what this step needs. Put rare options behind "More", a long press with a visible alternative, or a second step.
- Choose a sensible default instead of asking. Ask only when a wrong guess costs the user something.
- Don't add a setting to avoid making a design decision.
- A dialog must not open another dialog. A sheet must not need scrolling to reach its main button.
- Frequent actions stay in the same place on every screen.

## 4. Wording

Short, specific, honest, in the words the app already uses.

| Instead of | Write |
|---|---|
| Are you sure you want to proceed? | Delete this message? |
| Yes / OK | Delete, Send, Leave (the verb) |
| An unexpected error occurred | Couldn't send. Your message is still here. |
| No data available | What belongs here and how to start it |
| Successfully completed | Nothing if the result is visible, otherwise "Saved" |

- An error says what failed, what is safe, and what to do next.
- Never claim more than the app knows. An uncertain send is "not confirmed", not "sent" or "failed".
- A disabled control needs a visible reason or shouldn't be there.
- Text follows the translation rule in `AGENTS.md`: resources, all languages, room for longer words.

## 5. Feedback and mistakes

- Every tap shows something at once, even if the work takes longer.
- Success appears only after the real result, not after the request.
- Offer Undo for anything reversible. Confirm only what can't be undone.
- A failed form keeps what was typed and marks the field.
- Long work shows progress and can be cancelled when cancelling is safe.

## 6. Real hands and real moments

People use this while walking, tired, in sunlight, with one thumb. Check:

- the main action is reachable with a thumb, and destructive actions are not next to frequent ones;
- it can be done without remembering something from another screen;
- after an interruption the draft, scroll position and selection are still there;
- it still works with a long name, a 1,000-person group, an emoji-only message, and Arabic inside English.

## Report

List at most seven findings, worst first. Skip taste unless the user asked for it.

```text
Screens seen (file, theme, text size, language):
Main thing noticed first, and is it the right one:
Findings: [blocks the task / slows people down / polish] what is seen -> smallest fix
Removed or simplified:
Not checked:
```

"Modern", "clean" and "polished" are not findings or evidence. If the screen is good, say so and stop.
