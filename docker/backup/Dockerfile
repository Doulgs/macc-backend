# PostgreSQL tools plus age (encryption) and rclone (copy to another place).
FROM postgres:18-alpine
RUN apk add --no-cache age rclone
COPY backup.sh restore.sh /usr/local/bin/
RUN chmod 0755 /usr/local/bin/backup.sh /usr/local/bin/restore.sh
ENTRYPOINT ["/usr/local/bin/backup.sh"]
