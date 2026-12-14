
#!/bin/bash

set -e

BOOTSTRAP_SERVER="${KAFKA_BOOTSTRAP_SERVER:-localhost:9092}"
KAFKA_TOPICS="${KAFKA_TOPICS_CLI:-kafka-topics.sh}"
KAFKA_CONFIGS="${KAFKA_CONFIGS_CLI:-kafka-configs.sh}"

echo "Creating LineLess Kafka topics..."

until "$KAFKA_TOPICS" --bootstrap-server "$BOOTSTRAP_SERVER" --list >/dev/null 2>&1; do
  echo "Waiting for Kafka at $BOOTSTRAP_SERVER..."
  sleep 2
done

# Customer joins a queue
"$KAFKA_TOPICS" \
  --bootstrap-server "$BOOTSTRAP_SERVER" \
  --create \
  --if-not-exists \
  --topic queue-joined \
  --partitions 1 \
  --replication-factor 1

# Admin calls the next customer
"$KAFKA_TOPICS" \
  --bootstrap-server "$BOOTSTRAP_SERVER" \
  --create \
  --if-not-exists \
  --topic turn-called \
  --partitions 1 \
  --replication-factor 1

# Customer completes their turn
"$KAFKA_TOPICS" \
  --bootstrap-server "$BOOTSTRAP_SERVER" \
  --create \
  --if-not-exists \
  --topic queue-completed \
  --partitions 1 \
  --replication-factor 1

"$KAFKA_TOPICS" \
  --bootstrap-server "$BOOTSTRAP_SERVER" \
  --create \
  --if-not-exists \
  --topic queue-events \
  --partitions 1 \
  --replication-factor 1 \
  --config retention.ms=604800000

# --if-not-exists leaves existing topic settings unchanged, so enforce the
# requested retention value on every run as a separate idempotent alteration.
"$KAFKA_CONFIGS" \
  --bootstrap-server "$BOOTSTRAP_SERVER" \
  --alter \
  --entity-type topics \
  --entity-name queue-events \
  --add-config retention.ms=604800000

echo "LineLess Kafka topics created successfully."

echo "Available topics:"
"$KAFKA_TOPICS" \
  --bootstrap-server "$BOOTSTRAP_SERVER" \
  --list
