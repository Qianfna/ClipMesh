FROM scratch
COPY --chmod=0555 --chown=65532:65532 clipmesh-cloud /clipmesh-cloud
USER 65532:65532
EXPOSE 8790
ENTRYPOINT ["/clipmesh-cloud"]
CMD ["-listen", ":8790", "-state", "/data/cloud-accounts.json", "-behind-tls-proxy"]
