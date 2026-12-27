#!/bin/sh
# Creates the six topics and the two services' permissions. Safe to run again.
set -eu
export KAFKA_HEAP_OPTS=-Xmx128m
B=127.0.0.1:9092
topic() { /opt/kafka/bin/kafka-topics.sh --bootstrap-server $B --create --if-not-exists --topic "$1" \
  --partitions 3 --replication-factor 1 --config cleanup.policy=delete --config "retention.ms=$2" \
  --config min.insync.replicas=1 --config unclean.leader.election.enable=false; }
acl() { /opt/kafka/bin/kafka-acls.sh --bootstrap-server $B --add "$@" > /dev/null; }
DAY=86400000
topic securepay.payment-requests.v1 $((7*DAY))
topic securepay.fraud-assessments.v1 $((7*DAY))
topic securepay.payment-events.v1 $((30*DAY))
for t in payment-requests fraud-assessments payment-events; do topic securepay.$t.v1.dlq $((14*DAY)); done

# Backend: publishes requests, events and dead letters; reads fraud results.
for t in payment-requests.v1 payment-events.v1 payment-events.v1.dlq fraud-assessments.v1.dlq payment-requests.v1.dlq; do
  acl --allow-principal User:backend --operation Write --operation Describe --operation DescribeConfigs --topic securepay.$t
done
acl --allow-principal User:backend --operation Read --operation Describe --operation DescribeConfigs --topic securepay.fraud-assessments.v1
acl --allow-principal User:backend --operation Read --group securepay-fraud-results-v1
acl --allow-principal User:backend --operation Describe --cluster

# Fraud service: reads requests; publishes results and its dead letters.
acl --allow-principal User:fraud --operation Read --operation Describe --topic securepay.payment-requests.v1
for t in fraud-assessments.v1 payment-requests.v1.dlq; do
  acl --allow-principal User:fraud --operation Write --operation Describe --topic securepay.$t
done
acl --allow-principal User:fraud --operation Read --group securepay-fraud-assessor-v2
/opt/kafka/bin/kafka-topics.sh --bootstrap-server $B --list
echo "Kafka setup complete"
