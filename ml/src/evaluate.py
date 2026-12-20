"""Pure evaluation: never fits models or selects thresholds."""
import numpy as np
from sklearn.metrics import (average_precision_score, brier_score_loss, confusion_matrix,
                             f1_score, log_loss, precision_score, recall_score, roc_auc_score)


def validate_scores(target, scores):
    y, p = np.asarray(target), np.asarray(scores, dtype=float)
    if y.ndim != 1 or p.ndim != 1 or len(y) != len(p) or len(y) == 0:
        raise ValueError("Targets and probabilities must be nonempty aligned vectors")
    if not np.isin(y, [0, 1]).all() or len(np.unique(y)) != 2:
        raise ValueError("Evaluation requires both binary classes")
    if not np.isfinite(p).all() or (p < 0).any() or (p > 1).any():
        raise ValueError("Probabilities must be finite and in [0,1]")
    return y, p


def evaluate(target, scores, threshold):
    y, p = validate_scores(target, scores)
    if not np.isfinite(threshold) or not 0 < threshold < 1:
        raise ValueError("Threshold must be between zero and one")
    predictions = (p >= threshold).astype(int)
    tn, fp, fn, tp = confusion_matrix(y, predictions, labels=[0, 1]).ravel()
    return {
        "threshold": float(threshold), "precision": float(precision_score(y, predictions, zero_division=0)),
        "recall": float(recall_score(y, predictions)), "f1": float(f1_score(y, predictions)),
        "roc_auc": float(roc_auc_score(y, p)), "average_precision": float(average_precision_score(y, p)),
        "brier_score": float(brier_score_loss(y, p)), "log_loss": float(log_loss(y, p, labels=[0, 1])),
        "review_rate": float(predictions.mean()), "true_negatives": int(tn), "false_positives": int(fp),
        "false_negatives": int(fn), "true_positives": int(tp), "rows": len(y), "fraud_count": int(y.sum()),
    }
