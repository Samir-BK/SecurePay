"""Notebook isotonic ensemble: five chronological row folds, training partition only."""
import numpy as np
from sklearn.base import clone
from sklearn.calibration import CalibratedClassifierCV
from sklearn.model_selection import TimeSeriesSplit


def calibration_folds(features, target, n_splits=5):
    labels = np.asarray(target)
    if len(features) != len(labels) or not np.isin(labels, [0, 1]).all():
        raise ValueError("Calibration requires aligned binary labels")
    folds = list(TimeSeriesSplit(n_splits=n_splits).split(features))
    for train, calibration in folds:
        if train.max() >= calibration.min() or set(train) & set(calibration):
            raise ValueError("Calibration rows must follow estimator training rows")
        if len(np.unique(labels[train])) != 2 or len(np.unique(labels[calibration])) != 2:
            raise ValueError("Every calibration training/holdout fold must contain both classes")
    return folds


def fit_isotonic(estimator, features, target):
    model = CalibratedClassifierCV(estimator=clone(estimator), method="isotonic",
                                   cv=calibration_folds(features, target), ensemble=True)
    model.fit(features, target)
    return model
