#!/usr/bin/env bash
set -Eeuo pipefail
ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"; cd "$ROOT_DIR"
BACKUP_ROOT="${BACKUP_ROOT:-/var/backups/mayouye-shop}"; RETENTION_DAYS="${RETENTION_DAYS:-14}"
STAMP=$(date -u +%Y%m%dT%H%M%SZ); DEST="$BACKUP_ROOT/$STAMP"; mkdir -p "$DEST"; trap 'rm -rf "$DEST"' ERR
COMPOSE=(docker compose --env-file .env.prod -f docker-compose.prod.yml)
MYSQL_CID=$("${COMPOSE[@]}" ps -q mysql); BACKEND_CID=$("${COMPOSE[@]}" ps -q backend)
[[ -n "$MYSQL_CID" ]] || { echo 'MySQL container is not running'; exit 1; }; [[ -n "$BACKEND_CID" ]] || { echo 'Backend container is not running'; exit 1; }
docker exec "$MYSQL_CID" sh -c 'exec mysqldump --single-transaction --routines --events -uroot -p"$MYSQL_ROOT_PASSWORD" "$MYSQL_DATABASE"' | gzip -9 > "$DEST/mysql.sql.gz"
UPLOAD_VOL=$(docker inspect -f '{{ range .Mounts }}{{ if and (eq .Destination "/var/lib/shop/uploads") (eq .Type "volume") }}{{ .Name }}{{ end }}{{ end }}' "$BACKEND_CID")
[[ -n "$UPLOAD_VOL" ]] || { echo 'Backend uploads volume not found'; exit 1; }
docker run --rm -v "$UPLOAD_VOL:/source:ro" -v "$DEST:/backup" alpine:3.20 tar czf /backup/uploads.tar.gz -C /source .
printf '%s\n' "$STAMP" > "$DEST/manifest.txt"; find "$BACKUP_ROOT" -mindepth 1 -maxdepth 1 -type d -mtime "+$RETENTION_DAYS" -exec rm -rf -- {} +
echo "Backup complete: $DEST"
