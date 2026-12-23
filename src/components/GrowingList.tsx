import React, { useEffect, useRef, useState } from "react";

const STEP = 120;

interface GrowingListProps<T> {
  items: T[];
  children: (item: T, index: number) => React.ReactNode;
}

/** Draws the first rows of a long list and adds more as you get near the end (so thousands of tracks don't freeze the interface). */
export function GrowingList<T>({ items, children }: GrowingListProps<T>) {
  const [limit, setLimit] = useState(STEP);
  const endRef = useRef<HTMLDivElement | null>(null);

  useEffect(() => {
    const end = endRef.current;
    if (!end) return;
    const io = new IntersectionObserver((entries) => {
      if (entries.some((e) => e.isIntersecting)) setLimit((l) => l + STEP);
    });
    io.observe(end);
    return () => io.disconnect();
  }, [limit, items.length]);

  return (
    <>
      {items.slice(0, limit).map(children)}
      {items.length > limit && <div ref={endRef} className="h-10" aria-hidden />}
    </>
  );
}
