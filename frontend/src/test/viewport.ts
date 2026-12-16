// Minimal matchMedia implementation for deterministic desktop/mobile render tests.
export function setViewport(width: number) {
  Object.defineProperty(window, 'matchMedia', {
    configurable: true,
    writable: true,
    value: (query: string): MediaQueryList => {
      const min = /min-width:\s*([\d.]+)px/.exec(query)
      const max = /max-width:\s*([\d.]+)px/.exec(query)
      return {
        matches:
          Boolean(min || max) &&
          width >= Number(min?.[1] ?? 0) &&
          width <= Number(max?.[1] ?? Infinity),
        media: query,
        onchange: null,
        addListener: () => undefined,
        removeListener: () => undefined,
        addEventListener: () => undefined,
        removeEventListener: () => undefined,
        dispatchEvent: () => true,
      }
    },
  })
}
