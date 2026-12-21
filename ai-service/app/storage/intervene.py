"""Audited management-only retry grants. No new verdict, payload mutation or deadline extension."""
import argparse
import sys
from uuid import UUID
import psycopg
from .config import DatabaseSettings, MigrationCredentials
from .migrate import verify_boundary

ACTIONS={'RETRY_DELIVERY','RESUME_EVALUATION'}
REASONS={'BROKER_REPAIRED','DATABASE_REPAIRED','MODEL_RESTORED'}


def intervene(settings, credentials, operation, subject, action, operator, reason, grant=3):
    if action not in ACTIONS or reason not in REASONS or not 1<=grant<=5 or not 1<=len(operator.strip())<=64:
        raise ValueError('Invalid intervention')
    with psycopg.connect(**settings.connection_kwargs(migration_user=credentials.user,
                         migration_password=credentials.password.get_secret_value())) as conn:
        verify_boundary(conn,settings,migration=True)
        owner=conn.execute("SELECT pg_get_userbyid(nspowner)=current_user FROM pg_namespace WHERE nspname='risk'").fetchone()
        if not owner or not owner[0]:
            raise ValueError('Management role required')
        conn.execute('SELECT pg_advisory_xact_lock(%s)',(int(operation.int % (2**63-1)),))
        existing=conn.execute('''SELECT subject_id,action,operator_label,reason,grant_attempts FROM risk.interventions WHERE operation_id=%s''',(operation,)).fetchone()
        requested=(subject,action,operator,reason,grant)
        if existing:
            if existing!=requested:
                raise ValueError('Conflicting intervention identity')
            return
        if action=='RETRY_DELIVERY':
            row=conn.execute('SELECT attempts,max_attempts,state,first_delivered_at FROM risk.outbox WHERE id=%s FOR UPDATE',(subject,)).fetchone()
            if not row or row[2]!='HOLD' or row[3] is not None or row[1]+grant>100:
                raise ValueError('Only held unconfirmed outputs can be redriven')
            conn.execute('''UPDATE risk.outbox SET max_attempts=max_attempts+%s,state='READY',next_attempt_at=clock_timestamp(),
                lease_token=NULL,lease_until=NULL WHERE id=%s''',(grant,subject))
            old_limit=row[1]
        else:
            row=conn.execute('''SELECT attempts,max_attempts,state,model_eligible,deadline>clock_timestamp(),
                EXISTS(SELECT 1 FROM risk.assessments a WHERE a.request_id=r.request_id),active_output
                FROM risk.requests r WHERE request_id=%s FOR UPDATE''',(subject,)).fetchone()
            if not row or row[2]!='DEAD_LETTERED' or not row[3] or not row[4] or row[5] or row[1]+grant>100:
                raise ValueError('Only fresh eligible dead-lettered requests without a verdict can resume')
            delivered=conn.execute("SELECT first_delivered_at IS NOT NULL AND kind='DEAD_LETTER' FROM risk.outbox WHERE id=%s",(row[6],)).fetchone()
            if not delivered or not delivered[0]:
                raise ValueError('Dead-letter delivery must be confirmed first')
            conn.execute('''UPDATE risk.requests SET max_attempts=max_attempts+%s,state='READY',active_output=NULL,
                processing_token=NULL,processing_until=NULL,next_attempt_at=clock_timestamp(),updated_at=clock_timestamp()
                WHERE request_id=%s''',(grant,subject))
            old_limit=row[1]
        conn.execute('''INSERT INTO risk.interventions(operation_id,subject_id,action,operator_label,reason,grant_attempts,previous_limit,new_limit)
            VALUES (%s,%s,%s,%s,%s,%s,%s,%s)''',(operation,subject,action,operator,reason,grant,old_limit,old_limit+grant))


def main():
    parser=argparse.ArgumentParser(description='Audited risk-only recovery; original IDs, bytes and deadlines are preserved')
    parser.add_argument('--operation-id',required=True,type=UUID)
    parser.add_argument('--subject-id',required=True,type=UUID)
    parser.add_argument('--action',required=True,choices=sorted(ACTIONS))
    parser.add_argument('--operator',required=True)
    parser.add_argument('--reason',required=True,choices=sorted(REASONS))
    parser.add_argument('--grant-attempts',type=int,default=3)
    args=parser.parse_args()
    try:
        intervene(DatabaseSettings.from_environment(),MigrationCredentials.from_environment(),args.operation_id,
                  args.subject_id,args.action,args.operator,args.reason,args.grant_attempts)
    except Exception:
        print('Risk intervention failed code=INTERVENTION_REJECTED',file=sys.stderr)
        return 1
    print('Risk intervention committed')
    return 0


if __name__=='__main__':
    raise SystemExit(main())
