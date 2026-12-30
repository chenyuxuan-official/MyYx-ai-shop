#!/usr/bin/env bash
set -Eeuo pipefail
ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"; cd "$ROOT_DIR"
IMAGE_TAG="${1:?usage: rollback.sh IMAGE_TAG}"; [[ "$IMAGE_TAG" =~ ^[A-Za-z0-9_.-]+$ ]] || { echo 'Invalid image tag'; exit 2; }
IMAGE_REF="mayouye-shop-backend:$IMAGE_TAG"; docker image inspect "$IMAGE_REF" >/dev/null 2>&1 || { echo "Image not found: $IMAGE_REF" >&2; exit 1; }
export IMAGE_TAG; cp -f .env.prod .env.prod.rollback-$(date -u +%Y%m%dT%H%M%SZ)
docker compose --env-file .env.prod -f docker-compose.prod.yml up -d --no-build backend; docker compose --env-file .env.prod -f docker-compose.prod.yml ps backend
echo "Rollback started for image tag $IMAGE_TAG. Verify health before removing prior images."
