# compose-dnd: adopt or write it ourselves (#26)

**Verdict: adopt** `com.mohamedrejeb.dnd:compose-dnd:1.0.0-alpha02` (Apache-2.0), in `:desktop`,
for dragging between containers. `sh.calvin.reorderable` stays for reordering within a list.

## What was tried

A throwaway desktop project (not kept) on our Kotlin 2.4.0 and Compose 1.12.2, with headless
Compose UI tests driving the mouse over three lazy-list columns and a sidebar. The library is built
against Kotlin 2.4.21 and Compose 1.12.1 and compiled and ran here unchanged.

| Case | Result |
|---|---|
| Card dragged to another column | dropped there |
| Card dragged onto a sidebar | dropped there |
| Column with `canDrop = false` | nothing happens |
| List replaced and reordered mid-drag | drop still arrives |
| Dragged card removed from the data mid-drag | drop still arrives, with its data; the next drag works |
| Dragged card moved to another column mid-drag | drop still arrives |
| Click without movement | no drag, no drop |

## Why

It covers both drags we want with two modifiers, keeps the drag alive across the reloads that sync
causes, and is used in one file, so replacing it later is cheap. Writing our own would mean the
pointer tracking, the drag shadow, hit testing and drop animation for no gain.

## Traps, whoever uses it next

- **What is over what goes by the drag shadow's bounds, not the pointer.** `draggableContent` must be
  the same size as the item. A small shadow missed a sidebar the pointer was in the middle of.
- **The target overlapping the shadow most wins, however small the overlap.** With one droppable
  target, brushing it is enough. Register the neighbours as targets too and ignore drops on them.
- **The drop carries the data taken at the start.** Look the id up in the current tasks and ignore
  one that is gone or finished.
- A drag onto the sidebar needs one `DragAndDropContainer` around the sidebar and the page both, so
  it belongs in `DesktopApp`.

## Not tried

A real window and mouse, touch, auto-scroll, use alongside `sh.calvin.reorderable` on the same
items, and Android. The library is alpha and changed its API between 0.5 and 1.0.
