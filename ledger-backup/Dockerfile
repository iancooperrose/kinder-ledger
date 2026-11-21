# syntax=docker/dockerfile:1
# Nightly pg_dump into the data repo's backups/ folder, and the restore tool (D-58, D-77).
FROM postgres:18
RUN groupadd --system --gid 10001 app \
 && useradd --system --uid 10001 --gid 10001 --no-create-home --shell /usr/sbin/nologin app
COPY --chmod=755 backup.sh restore.sh entrypoint.sh /ops/
USER 10001:10001
ENTRYPOINT ["/ops/entrypoint.sh"]
CMD ["daily"]
