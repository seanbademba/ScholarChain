FROM public.ecr.aws/amazonlinux/amazonlinux@sha256:def78a1e7b7c3dc3e6a840ec5b70c94dddcb97099117ae1ba34dc7a39b8ba61d
RUN --mount=type=bind,source=emulator.rpm,target=/tmp/emulator.rpm \
    package="$(rpm -qp --queryformat '%{NAME} %{VERSION}-%{RELEASE} %{ARCH}' /tmp/emulator.rpm)" \
    && echo "$package" \
    && test "$package" = 'aws-emulator 1.0.665-1 aarch64' \
    && rpm -i /tmp/emulator.rpm \
    && rpm -q aws-emulator \
    && mkdir -p /home/emulator && chown 1000 /home/emulator
USER 1000
ENV HOME=/home/emulator EMULATOR_BIND_ADDRESS=0.0.0.0
ENTRYPOINT ["aws-emulator"]
