"""Reproduce notebook 02: TRANSFER -> engineering -> all-transfer time cutoffs -> eligibility."""
from dataclasses import dataclass
from pathlib import Path
import numpy as np
import pandas as pd
from .features import engineer_features

RAW_COLUMNS = ["step", "type", "amount", "oldbalanceOrg", "oldbalanceDest", "isFraud"]

@dataclass(frozen=True)
class DataSplits:
    train: pd.DataFrame
    validation: pd.DataFrame
    test: pd.DataFrame
    manifest: dict


def prepare_frame(raw: pd.DataFrame) -> DataSplits:
    missing = set(RAW_COLUMNS) - set(raw.columns)
    if missing:
        raise ValueError(f"Missing PaySim columns: {sorted(missing)}")
    transfers = raw.loc[raw["type"] == "TRANSFER", RAW_COLUMNS].drop(columns="type").copy()
    if transfers.empty or transfers.isna().any().any():
        raise ValueError("TRANSFER data must be nonempty without missing values")
    if not np.isfinite(transfers.to_numpy(dtype=float)).all():
        raise ValueError("TRANSFER values must be finite")
    if not transfers["isFraud"].isin([0, 1]).all():
        raise ValueError("isFraud must be binary")
    if (transfers["amount"] <= 0).any() or (transfers[["oldbalanceOrg", "oldbalanceDest"]] < 0).any().any():
        raise ValueError("Invalid transfer monetary inputs")
    if (transfers["step"] < 0).any() or (transfers["step"] % 1 != 0).any():
        raise ValueError("step must be a nonnegative integer")
    # Deliberately keep the notebook's sort implementation/tie order and quantile semantics.
    frame = engineer_features(transfers).sort_values("step").reset_index(drop=True)
    train_cutoff, validation_cutoff = frame["step"].quantile([0.70, 0.85]).tolist()
    frame["insufficient_funds"] = frame["amount"] > frame["sender_balance"]
    eligible = frame.loc[~frame["insufficient_funds"]].copy()
    parts = {
        "train": eligible.loc[eligible["step"] <= train_cutoff].copy(),
        "validation": eligible.loc[(eligible["step"] > train_cutoff) & (eligible["step"] <= validation_cutoff)].copy(),
        "test": eligible.loc[eligible["step"] > validation_cutoff].copy(),
    }
    if any(part.empty for part in parts.values()):
        raise ValueError("All chronological eligible splits must be nonempty")
    if not parts["train"]["step"].max() < parts["validation"]["step"].min() or not parts["validation"]["step"].max() < parts["test"]["step"].min():
        raise ValueError("Chronological split boundaries overlap")
    manifest = {
        "method": "TRANSFER; 0.70/0.85 all-transfer step quantiles; then amount<=sender_balance",
        "transfer_rows": len(frame), "eligible_rows": len(eligible),
        "train_cutoff": float(train_cutoff), "validation_cutoff": float(validation_cutoff),
        "splits": {name: {"rows": len(part), "min_step": int(part["step"].min()), "max_step": int(part["step"].max())} for name, part in parts.items()},
    }
    return DataSplits(**parts, manifest=manifest)


def load_splits(path: Path) -> DataSplits:
    if not Path(path).is_file():
        raise FileNotFoundError(f"PaySim CSV not found: {path}")
    return prepare_frame(pd.read_csv(path, usecols=RAW_COLUMNS))
