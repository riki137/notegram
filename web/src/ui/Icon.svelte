<script module lang="ts">
  const paths = {
    // Centered by its weight and not by its edges: the wing on the right makes it look off in a circle.
    send: "M2.5 13 18.500 5l-5 16-3.500-6.500zM10 14.500 18.500 5",
    attach: "m20 11-8.5 8.5a5 5 0 0 1-7-7L13 4a3.3 3.3 0 0 1 4.7 4.7l-8.5 8.5a1.7 1.7 0 0 1-2.4-2.4L14.500 7",
    emoji: "M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18M8.500 14.500a4.500 4.500 0 0 0 7 0M9 9.500v.01M15 9.500v.01",
    search: "M10.500 17a6.500 6.500 0 1 0 0-13 6.500 6.500 0 0 0 0 13M20 20l-4.800-4.800",
    settings: "M4 7h9M17 7h3M4 17h3M11 17h9M15 9.200a2.200 2.200 0 1 0 0-4.400 2.200 2.200 0 0 0 0 4.400M9 19.200a2.200 2.200 0 1 0 0-4.400 2.200 2.200 0 0 0 0 4.400",
    close: "M6 6l12 12M18 6 6 18",
    back: "M19 12H5M11 6l-6 6 6 6",
    next: "M9 6l6 6-6 6",
    down: "M12 5v14M6 13l6 6 6-6",
    older: "M5 15.5l7-7 7 7",
    newer: "M5 8.5l7 7 7-7",
    calendar: "M4 6h16v14H4zM4 10.5h16M8.5 3.5V8M15.5 3.5V8",
    check: "m5 12.500 4.500 4.500L19 7.500",
    clock: "M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18M12 7v5l3 2",
    alert: "M12 8v5M12 16.500v.01M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18",
    copy: "M9 9h11v11H9zM15 9V4H4v11h5",
    edit: "M4 20l1-4L16.500 4.500l3 3L8 19z",
    trash: "M5 7h14M10 7V4h4v3M7 7l1 13h8l1-13",
    download: "M12 4v11M7 11l5 5 5-5M5 20h14",
    select: "M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18M8 12.500l3 3 5-6",
    file: "M6 3h8l4 4v14H6zM14 3v4h4",
    play: "M8 5v14l11-7z",
    more: "M12 6v.01M12 12v.01M12 18v.01",
    retry: "M19 12a7 7 0 1 1-2-5M19 4v4h-4",
  };
  export type IconName = keyof typeof paths;
</script>

<script lang="ts">
  let { name, size = 24 }: { name: IconName; size?: number } = $props();
</script>

<svg width={size} height={size} viewBox="0 0 24 24" fill={name === "play" ? "currentColor" : "none"} stroke="currentColor"
  stroke-width={name === "more" ? 3 : 1.8} stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d={paths[name]} /></svg>
