"""Select on validation only: zero FN, highest precision, then lowest review rate."""
from dataclasses import dataclass
import numpy as np
import pandas as pd
from .evaluate import evaluate

@dataclass(frozen=True)
class ThresholdSelection:
    threshold: float
    validation_metrics: dict
    table: pd.DataFrame


def select_threshold(validation_target, validation_scores):
    # Match the notebook's exact numpy grid, including its floating-point boundaries.
    table = pd.DataFrame([evaluate(validation_target, validation_scores, float(t)) for t in np.arange(0.05, 1.0, 0.05)])
    eligible = table.loc[table["false_negatives"] == 0]
    if eligible.empty:
        raise ValueError("No validation threshold achieves zero false negatives; no model is promoted")
    best = eligible.sort_values(["precision", "review_rate"], ascending=[False, True]).iloc[0]
    threshold = float(best["threshold"])
    return ThresholdSelection(threshold, evaluate(validation_target, validation_scores, threshold), table)
