"""Notebook candidate feature engineering and selected model input contract."""
import numpy as np
import pandas as pd
from .config import FEATURES


def engineer_features(transfers: pd.DataFrame) -> pd.DataFrame:
    frame = transfers.rename(columns={"oldbalanceOrg": "sender_balance", "oldbalanceDest": "recipient_balance"}).copy()
    frame["amount_to_balance_ratio"] = frame["amount"] / frame["sender_balance"].clip(lower=1)
    frame["remaining_balance"] = frame["sender_balance"] - frame["amount"]
    frame["sender_zero_balance"] = (frame["sender_balance"] == 0).astype(int)
    frame["recipient_zero_balance"] = (frame["recipient_balance"] == 0).astype(int)
    return frame


def model_features(frame: pd.DataFrame) -> pd.DataFrame:
    """Never include labels, step, post-balances or notebook shortcut features in fitting."""
    missing = set(FEATURES) - set(frame.columns)
    if missing:
        raise ValueError(f"Missing model features: {sorted(missing)}")
    result = frame.loc[:, list(FEATURES)].copy()
    if result.empty or not np.isfinite(result.to_numpy(dtype=float)).all():
        raise ValueError("Model features must be nonempty and finite")
    if (result["amount"] <= 0).any() or (result[["sender_balance", "recipient_balance"]] < 0).any().any():
        raise ValueError("Amounts must be positive and balances nonnegative")
    if (result["amount"] > result["sender_balance"]).any():
        raise ValueError("Model input must contain eligible transfers only")
    return result
