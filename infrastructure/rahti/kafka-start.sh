#!/bin/sh
# Writes the broker configuration, prepares storage once, then starts Kafka.
set -eu
cat > /tmp/server.properties <<CONF
process.roles=broker,controller
node.id=1
controller.quorum.voters=1@127.0.0.1:9094
controller.listener.names=CONTROLLER
# Only SASL_SSL is reachable from other pods; the plain listeners are loopback-only.
listeners=SASL_SSL://0.0.0.0:9093,LOCAL://127.0.0.1:9092,CONTROLLER://127.0.0.1:9094
advertised.listeners=SASL_SSL://kafka.securepay.svc:9093,LOCAL://127.0.0.1:9092
listener.security.protocol.map=SASL_SSL:SASL_SSL,LOCAL:PLAINTEXT,CONTROLLER:PLAINTEXT
inter.broker.listener.name=LOCAL
sasl.enabled.mechanisms=SCRAM-SHA-512
listener.name.sasl_ssl.scram-sha-512.sasl.jaas.config=org.apache.kafka.common.security.scram.ScramLoginModule required;
ssl.keystore.type=PEM
ssl.keystore.location=/pem/kafka.pem
authorizer.class.name=org.apache.kafka.metadata.authorizer.StandardAuthorizer
super.users=User:ANONYMOUS
allow.everyone.if.no.acl.found=false
auto.create.topics.enable=false
log.dirs=/var/lib/kafka/data/logs
num.partitions=3
default.replication.factor=1
min.insync.replicas=1
offsets.topic.replication.factor=1
transaction.state.log.replication.factor=1
transaction.state.log.min.isr=1
unclean.leader.election.enable=false
group.initial.rebalance.delay.ms=0
CONF
/opt/kafka/bin/kafka-storage.sh format --ignore-formatted --config /tmp/server.properties \
  --cluster-id MkU3OEVBNTcwNTJENDM2Qk \
  --add-scram "SCRAM-SHA-512=[name=backend,password=$BACKEND_PASSWORD]" \
  --add-scram "SCRAM-SHA-512=[name=fraud,password=$FRAUD_PASSWORD]"
exec /opt/kafka/bin/kafka-server-start.sh /tmp/server.properties
