# Drag-and-drop metric cards: design

## Intent
Wall tablet (API 24) shows a fixed grid of `MetricCard`s. The owner wants to rearrange them by dragging, and keep the layout across restarts.

## Goals
- Long-press a card, drag it, drop on another card: the two swap places.
- Order persists in SharedPreferences, separately for landscape and portrait.

## Non-goals
Resize, hide, animated reflow of other cards, reset-order gesture, new dependencies.

## Anti-goals
Chart jank while dragging (AGENTS.md: cheap per frame). A long-press or drag cycling chart mode.

## Constraints
- Short tap anywhere still cycles `mode` (root `clickable` in `Dashboard`).
- Reuse `Metric.id` as the stable card key. `DashboardViewModel` is unchanged: it rebuilds cards every sample, so order lives in the UI.
- No per-frame allocation; do not capture the newest `card` in cached layers.

## Approaches
- **A (chosen)**: hand-rolled `pointerInput` + `detectDragGesturesAfterLongPress`, dragged card moved with `graphicsLayer` translation. No dependency, fixed grid and chart layers untouched.
- B: reorderable-grid library. Rejected: needs LazyGrid rewrite and a new dependency, risks the chart caching.

## Decisions (user)
- Swap on drop. Drop on an empty cell or outside the grid: snap back.
- Dragged card scales about 5% with elevation; target card gets a thin outline.
- Saved id list is never pruned; ids not currently present are ignored for display, so a returning metric regains its slot. Ids not in the list go last.
- Separate order per orientation; a never-rearranged orientation shows source order.
- System long-press timeout. A long-press or drag never cycles mode.

## Left to builder
Exact scale/elevation values, SharedPreferences file and key names.
