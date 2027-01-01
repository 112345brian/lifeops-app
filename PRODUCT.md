# Product

<!-- impeccable:product-schema 1 -->

## Platform

android

## Users

Technical self-hosters: people happy to run their own server and write scripts, planning their own tasks, events and habits from an Android phone and a Windows computer.

## Product Purpose

An open-source, self-hosted planner. It puts tasks into the day around events, builds habits, and pushes what matters now to where it can be seen without opening the app.

## Positioning

The self-hosted alternative to FlowSavvy, and a superset of it: robust scripting and rules, widgets that can be scheduled and configured, and habits that can count from when they were last done.

## Operating Context

Best at glancing. Widgets, notifications and the daily briefing are the main way LifeOps is read; opening the app is for changing things. Information is pushed by the device itself or by the user's own server (Firebase Cloud Messaging), and the app keeps working with no server.

## Capabilities and Constraints

- Android app and Compose desktop app (Windows), sharing Kotlin code.
- Never remove a LifeOps capability to match FlowSavvy.
- Copy FlowSavvy's workflows and layout, never its name, logo, illustrations, text or code (`docs/flowsavvy_parity.md`).
- Missed habits stay owed; they are never auto-ignored.
- The user can choose whether priority or deadlines win when time is short.
- Third-party keys are the user's own; none is shipped.

## Product Principles

1. The glance comes first: a widget or notification should answer without a tap.
2. What is shown, and when, is the user's to configure and script.
3. Habits count from what actually happened.
4. It works on the device alone; a server makes it live.

## Accessibility & Inclusion

Standard: readable contrast, large system fonts work, 48dp touch targets.
