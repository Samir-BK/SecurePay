"""Bounded full-jitter backoff. Persisted evaluation/publication budgets never reset on restart."""
from random import SystemRandom


class RetryPolicy:
    def __init__(self, base_seconds=0.5, max_seconds=5, random=None):
        self.base_seconds, self.max_seconds = base_seconds, max_seconds
        self.random = random or SystemRandom().random

    def delay(self, attempt):
        ceiling = min(self.max_seconds, self.base_seconds * 2 ** min(max(attempt - 1, 0), 20))
        return self.random() * ceiling
