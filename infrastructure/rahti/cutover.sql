\set ON_ERROR_STOP on
-- ONE-WAY: after this, every customer transfer must be assessed before it can be posted.
BEGIN;
INSERT INTO fraud_policies(policy_version,model_version,model_digest,low_risk_threshold,approved_at,enabled)
VALUES ('demo-v1','1.0.0',decode('d41ae85a1fd765b2e4381cac3f3610045e62d6fb0de452cb1b4e7864613be747','hex'),0.250000,clock_timestamp(),true);
UPDATE transfer_execution_control SET mode='ASYNCHRONOUS',policy_version='demo-v1' WHERE singleton;
COMMIT;
SELECT mode, policy_version FROM transfer_execution_control;
