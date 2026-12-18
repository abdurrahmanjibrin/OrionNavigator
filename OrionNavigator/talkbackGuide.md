# TalkBack Accessibility Guide for Android Apps

**Purpose:** A practical implementation guide for making an Android app understandable and usable with TalkBack, Google's Android screen reader. It is written with ORION, a BLE-assisted Smart Path Finder, in mind, but the rules apply to other mobile apps too.

> **Core principle:** TalkBack should communicate the meaning, purpose, state, and available action of each meaningful UI element. It should not narrate every visual decoration, repeat text that Android already exposes, or announce every internal update.

This guide is implementation guidance, not a requirement to make every screen produce a fixed spoken script. Actual wording can vary by Android version, TalkBack version, language, device, and the user's verbosity settings.

---

## 1. Understand the two speech systems

Do not treat these as the same feature:

1. **TalkBack** is the Android screen reader. It reads accessible UI semantics as the user moves accessibility focus around the screen.
2. **ORION voice guidance** is the app's own navigation audio. It gives route instructions such as "Turn left in 10 meters."

They have different jobs. TalkBack should explain the interface and its controls. ORION voice guidance should communicate navigation decisions and important safety information. Do not use the app's own text-to-speech to read the entire screen when TalkBack already does that; this creates duplicate speech.

When both are enabled, avoid sending duplicate messages through both channels. Keep navigation guidance concise, actionable, and tied to meaningful events. Do not disable, silence, or override TalkBack to make the app's own voice easier to hear. Test the combination on real devices and handle audio focus/interruption behavior carefully.

## 2. What TalkBack should announce

| UI element or event | What should be exposed | Example |
|---|---|---|
| Screen title | A clear screen name; mark it as a heading where appropriate | "Choose destination, heading" |
| Visible text | The actual meaningful text, once | "Recent destinations" |
| Text button | The button's visible name; Android supplies the role | "Start navigation, button" |
| Icon-only button | A concise name describing its action; Android supplies the role | "Search destinations, button" |
| Input field | Its label, current value when relevant, and useful hint/error | "Destination, edit box. Enter a place name" |
| Switch or checkbox | Name and current state; allow the user to change it | "Voice guidance, switch, on" |
| Selectable item | Name and selected/unselected state | "Campus Library, selected" |
| Progress | Meaningful progress or completion milestones, not every tiny update | "Route calculation complete" |
| Error | What failed and, where possible, what the user can do next | "Location unavailable. Check location permission" |
| Important status change | A concise update when the user needs to know it without searching for it | "Route recalculated" |
| Navigation decision | A timely, actionable instruction through ORION voice guidance | "Turn left at the next junction" |

### What should usually NOT be announced

- Decorative icons, illustrations, background shapes, separators, shadows, and purely visual animation.
- An icon inside a button when the button already has a useful accessible name.
- The same text twice because both a parent and its child expose it.
- The word "button", "switch", or "text field" inside a label when Android already exposes the control role.
- Styling details such as "blue icon", "rounded card", or "large text" unless the appearance itself conveys necessary information not available another way.
- Internal diagnostics such as raw BLE RSSI values, beacon identifiers, sensor polling messages, debug logs, or raw latitude/longitude during normal navigation.
- Repeated location, distance, or signal-strength updates that do not change what the user should do.
- Loading animations or routine background refreshes that do not require user action.

Do not hide meaningful information just because it is not spoken. Provide a usable text alternative or an accessible control when information is important to completing a task.

## 3. Labels: short, specific, and non-redundant

1. Use the visible text as the accessible name whenever it already describes the control.
2. Give icon-only controls a meaningful action label. Prefer **"Clear destination"** over **"X icon"**.
3. Describe the purpose or result of an interaction, not how the element looks.
4. Do not append the control type to the label. Use **"Start navigation"**, not **"Start navigation button"**.
5. Keep labels unique when items have different meanings. A list of destinations should expose each destination's name, not label every row simply "Destination".
6. Avoid long paragraphs in `contentDescription`. Use a concise label for a control and let meaningful visible text remain separately accessible.
7. Do not add `contentDescription` to ordinary text solely to make it readable. Android accessibility services already announce text components.
8. Localize labels, hints, errors, and navigation messages. Do not build labels by concatenating fragments that may sound unnatural in another language.

### Good and bad examples

| Avoid | Prefer |
|---|---|
| "Search icon button" | "Search destinations" |
| "Blue arrow pointing left" | "Back" (if it navigates back) |
| "Start navigation button" | "Start navigation" |
| "The voice guidance toggle switch is currently enabled" | "Voice guidance, on" |
| "RSSI minus 68 dBm, beacon number 4 detected" | No normal-user announcement; expose diagnostics only in a deliberate diagnostics view |
| "Your current distance is now 118 meters…117 meters…116 meters…" | Announce distance at meaningful, tested guidance milestones only |

## 4. Avoid duplicate and unnecessary focus stops

A user moving through the screen with TalkBack should encounter meaningful items in a predictable order.

- Make each actionable control one accessibility stop.
- Do not expose a button and then separately expose its decorative icon and the same label as extra stops.
- Do not make every `Text`, `Icon`, `Row`, `Column`, and card wrapper focusable by default or by custom code.
- Group closely related non-interactive text when it forms one understandable unit, but do not combine unrelated controls into one inaccessible mega-element.
- If a card is one action, make the card one actionable element with a clear name. If it contains separate actions, expose those actions separately and clearly.
- Keep the focus sequence aligned with the task: screen heading, relevant information, primary action, secondary actions.
- Do not move accessibility focus unexpectedly after ordinary state updates. Move it only when the user changes context, such as opening a dialog or navigating to another screen.
- Ensure dialogs and sheets expose their title and controls, and that focus returns sensibly when they close.

Use the platform's normal focus order first. Only customize traversal order when testing proves the default order is confusing. In Jetpack Compose, `isTraversalGroup` and `traversalIndex` are available for specific cases; do not use them as a substitute for a logical layout.

## 5. Dynamic content and announcements

Dynamic content is a common source of excessive speech.

### Announce a change only when it matters

Before announcing a state change, ask:

- Does the user need to know this now?
- Does it change the next action, indicate a meaningful result, or report a problem?
- Has this exact information already been announced?
- Is the message actionable and understandable without visual context?

If the answer is no, update the UI quietly.

### Live-region rules

- Use a **polite** live region for important, non-urgent updates that should be announced when TalkBack can do so without unnecessarily interrupting the user.
- Reserve **assertive** announcements for genuinely urgent, time-critical information. Overuse can interrupt other speech and become disruptive.
- Do not mark the whole screen, a whole scrolling list, or a frequently changing panel as a live region.
- Do not use live regions for continuously changing values such as countdowns, sensor readings, or distance values updated many times per minute.
- Avoid announcing an event through both a live region and a separate manual text-to-speech/announcement call.
- Do not generate announcements for every recomposition, network response, sensor poll, or animation frame. Announce meaningful state transitions, not implementation activity.

Prefer exposing correct semantic state on the relevant control or status element. Avoid manual announcements for ordinary button presses or state changes that TalkBack can already infer from the control's label, role, and state.

## 6. ORION-specific spoken-feedback policy

ORION assists a person with visual impairment. Its speech must prioritize information that helps the person make a safe navigation decision.

### 6.1 ORION UI: TalkBack reads the interface

Examples of suitable accessible labels and status text:

- Screen heading: **"ORION navigation"**
- Destination input: **"Destination, edit box"**
- Destination search action: **"Search destinations, button"**
- Start action: **"Start navigation, button"**
- Stop action: **"End navigation, button"**
- Voice guidance setting: **"Voice guidance, switch, on"**
- Location permission problem: **"Location permission is off. Enable location permission to use navigation"**
- Connection problem, when it affects the task: **"Beacon signal unavailable. Navigation accuracy may be reduced"**

The exact phrase should match the real state. Do not claim that a location is accurate, a route is safe, or an obstacle is present unless the system has enough evidence to support that claim.

### 6.2 ORION voice guidance: speak route decisions

Use concise instructions that make sense without looking at the screen. Examples:

| Situation | Example spoken guidance |
|---|---|
| Navigation starts | "Navigation started. Destination: Campus Library" |
| Approaching a decision point | "Continue straight for 20 meters" |
| Turn required | "Turn left at the next junction" |
| Route changes | "Route changed. Follow the new directions" |
| User reaches destination | "You have arrived at Campus Library" |
| Location becomes unavailable | "Location signal lost. Stop and wait while ORION tries to locate you" |
| Confirmed urgent obstacle | "Stop. Obstacle detected ahead" |

These are wording examples, not fixed distance thresholds. Choose announcement timing through field testing with target users and the actual sensor accuracy. Never issue a potentially dangerous instruction based on a noisy RSSI sample alone.

### 6.3 Do not speak raw sensor activity during normal use

Normally keep these silent:

- "Scanning for BLE beacons."
- "Beacon 1 detected."
- "RSSI is minus 65 dBm."
- "Calculating Dijkstra shortest path" or other implementation details.
- Every small change in estimated distance.
- Repeated "You are here" or "Location updated" messages when nothing meaningful changed.

If these details are useful for developers, provide an optional diagnostics screen. Label the screen and its values clearly, and do not mix diagnostic narration into normal route guidance.

### 6.4 Prevent overlapping speech

- Do not read all screen text with ORION's own TTS while TalkBack is reading the same content.
- Do not repeat the same turn instruction through multiple announcement mechanisms.
- Do not continuously interrupt TalkBack with low-priority updates.
- Keep a clear user control for enabling/disabling ORION voice guidance; expose its current state to TalkBack.
- Test navigation with TalkBack enabled and ORION voice guidance enabled at the same time. Confirm that critical instructions remain understandable and routine updates do not create a speech stream.

## 7. Implementation guidance

Use native Android and Jetpack Compose components wherever possible. Built-in controls generally provide role, state, and interaction semantics more reliably than custom speech code.

### 7.1 Jetpack Compose

**Text:** Do not add a duplicate `contentDescription` to a normal `Text` composable. Its text is already exposed to accessibility services.

**Decorative icon:** Give it a null description when it adds no independent meaning.

```kotlin
Icon(
    imageVector = Icons.Default.LocationOn,
    contentDescription = null // Decorative; nearby text conveys the meaning.
)
```

**Icon-only action:** Label the action on the interactive control, not on both the control and its icon.

```kotlin
IconButton(onClick = onSearch) {
    Icon(
        imageVector = Icons.Default.Search,
        contentDescription = stringResource(R.string.search_destinations)
    )
}
```

**Heading:** Expose meaningful section headings as headings.

```kotlin
Text(
    text = stringResource(R.string.choose_destination),
    modifier = Modifier.semantics { heading() }
)
```

**Important status update:** Use a polite live region only for a meaningful status that should be announced without taking focus.

```kotlin
Text(
    text = statusMessage,
    modifier = Modifier.semantics {
        liveRegion = LiveRegionMode.Polite
    }
)
```

Do not apply this to a rapidly changing value or an entire screen. Ensure the status changes only when a meaningful event occurs.

**Group related read-only information:** When a small group should be read as one unit, consider merging its descendants. Keep separately actionable child controls outside that merged group.

```kotlin
Row(
    modifier = Modifier.semantics(mergeDescendants = true) {}
) {
    Text("Campus Library")
    Text("120 meters away")
}
```

Use built-in `Button`, `Switch`, `Checkbox`, `TextField`, and other Material/Foundation components before adding custom semantics. Add custom `Role`, `stateDescription`, or actions only when the built-in component does not expose the correct meaning.

### 7.2 Android Views (XML / classic Views)

- A `TextView` normally exposes its text automatically; do not set a duplicate `contentDescription` on it.
- Give an icon-only `ImageButton` a concise action description.
- Mark purely decorative views as not important for accessibility, for example with `android:importantForAccessibility="no"`.
- Use a real label for each input. Use `android:labelFor` where appropriate and provide useful hints without relying on placeholder text as the only label.
- Use standard buttons, switches, checkboxes, and input widgets when possible so their roles and states are exposed correctly.
- Use screen-reader grouping only when several related pieces of information should be announced together. Do not group unrelated actions.

### 7.3 Touch targets

Make interactive touch targets at least **48 dp × 48 dp** where practical. A control that is announced correctly but is difficult to locate or activate is still inaccessible.

## 8. Focus order and screen structure

For each screen, define the expected reading sequence. A typical ORION destination screen could be:

1. Screen heading: "Choose destination"
2. Destination field and its label/hint
3. Search or destination results
4. Selected destination and useful details
5. Primary action: "Start navigation"
6. Secondary actions, such as "Clear destination" or "Back"

The exact order must follow the actual visual and task order. Do not make users swipe through decorative elements, hidden controls, stale results, or repeated labels before reaching the main action.

## 9. Language and speech quality

- Use the correct locale for the screen's text and ORION's voice prompts.
- Prefer short, familiar words and direct instructions.
- Expand abbreviations that may be unclear when spoken. For example, do not assume users know "RSSI" or "BLE".
- Avoid punctuation-heavy labels, emoji-only names, unexplained codes, and internal variable names.
- Keep terminology consistent. Do not alternate between "destination", "target", and "endpoint" for the same concept unless they mean different things.
- Verify pronunciation of place names, building names, and Indonesian/English mixed terms on the actual text-to-speech engine.

## 10. Testing procedure

Test with TalkBack enabled on a physical Android phone. Emulator behavior and available services may differ from a real device.

1. Turn TalkBack on in Android Accessibility settings.
2. Open ORION and move through every screen using TalkBack swipe navigation. Do not rely only on tapping controls visually.
3. Listen to every focus stop. Check whether the label, role, and state are correct and whether any information is repeated.
4. Activate every button, switch, field, list item, dialog, and sheet using TalkBack.
5. Confirm that the focus order follows the task and that focus is not unexpectedly lost or moved.
6. Trigger success, error, loading, permission, route-change, and connection states. Check that only meaningful changes are announced.
7. Test ORION voice guidance both with TalkBack off and with TalkBack on. Listen for duplicated, overlapping, or excessively frequent speech.
8. Test at least the supported app languages and more than one Android device/TalkBack version where possible.
9. Use Android Accessibility Scanner and the Compose Layout Inspector / semantics tree to find missing labels, unintended focusable nodes, and duplicated semantics. Automated tools do not replace testing with TalkBack and users.
10. Ask people who use screen readers in daily life to test real navigation tasks. A developer's own test is not a substitute for their experience.

## 11. ORION acceptance checklist

A screen is ready for release only when the relevant items below pass:

- [ ] Every actionable control has a clear, unique, localized accessible name.
- [ ] TalkBack announces the correct role and current state for controls.
- [ ] Visible text is not announced twice because of duplicate descriptions.
- [ ] Decorative icons and layout-only elements do not create unnecessary focus stops.
- [ ] The focus order follows the user's task and does not skip important information.
- [ ] Inputs have labels, useful instructions, and understandable error messages.
- [ ] Important status changes are announced once, at the right priority.
- [ ] Frequently changing sensor data does not generate continuous announcements.
- [ ] ORION voice guidance does not repeat the screen reader's UI narration.
- [ ] Navigation prompts are concise, actionable, timely, and based on sufficiently reliable data.
- [ ] Critical warnings are not hidden by suppressing TalkBack or forcing users to change their verbosity settings.
- [ ] All important tasks can be completed with TalkBack, not only by visually tapping the screen.

## 12. Common causes of “TalkBack reads too many words”

When debugging ORION, inspect these first:

1. **Duplicate `contentDescription`:** A button has visible text and also a longer description that repeats the same text.
2. **Role repeated in the label:** The app says "Start button" and TalkBack adds "button" again.
3. **Decorative children exposed:** An icon, image, or label inside an already accessible button becomes another focus stop.
4. **Too many focusable containers:** Layout wrappers, cards, and text nodes are all individually focusable without a user benefit.
5. **Whole-screen live region:** A change anywhere in a large region can cause far too much speech.
6. **High-frequency updates:** Location, BLE, RSSI, distance, or route state is announced on every sensor update.
7. **Two speech engines saying the same thing:** ORION's own TTS and TalkBack both read the same UI message.
8. **Manual announcement calls:** The app manually speaks a confirmation that TalkBack already announces from the updated control or status.

Fix the semantics and event logic at the source. Do not solve this by asking users to lower TalkBack verbosity: verbosity is a user preference and may affect every app on their device.

---

## 13. Trusted references

The guide is based primarily on official Android and W3C guidance. Review these references when implementing or auditing the app:

1. **Android Developers — Make apps more accessible**  
   https://developer.android.com/guide/topics/ui/accessibility/apps  
   Labels, descriptions, roles, redundant descriptions, text semantics, and decorative elements.

2. **Android Developers — Principles for improving app accessibility**  
   https://developer.android.com/guide/topics/ui/accessibility/principles  
   General accessibility principles and Compose semantics, including grouping and hiding decorative content.

3. **Android Developers — Jetpack Compose semantics**  
   https://developer.android.com/develop/ui/compose/accessibility/semantics  
   Roles, state descriptions, headings, live regions, and semantic grouping.

4. **Android Developers — Modify traversal order**  
   https://developer.android.com/develop/ui/compose/accessibility/traversal  
   Accessibility focus order and the careful use of traversal groups and indices.

5. **Android Developers — Make apps more accessible (Views)**  
   https://developer.android.com/guide/topics/ui/accessibility/views/apps-views  
   View-based accessibility and the recommended 48 dp × 48 dp touch target.

6. **Android Accessibility Help — Customize TalkBack settings**  
   https://support.google.com/accessibility/android/answer/6283655  
   TalkBack verbosity and user-configurable speech preferences. This is why an app should not depend on a particular verbosity preset.

7. **W3C — Understanding WCAG 2.2**  
   https://www.w3.org/WAI/WCAG22/Understanding/  
   Relevant principles include meaningful sequence/focus order, headings and labels, input assistance, name-role-value, and status messages. WCAG is written for web content, but these principles are useful cross-platform accessibility checks; Android's native guidance remains the implementation reference for Android apps.

---

**Final rule for ORION:** TalkBack should make the interface understandable. ORION voice guidance should help the user navigate. Keep those responsibilities separate, announce only meaningful changes, and verify the result with people who rely on screen readers.
