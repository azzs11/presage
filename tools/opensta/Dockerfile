# OpenSTA at a pinned commit, built as its own Ubuntu 24.04 Dockerfile does.
# Used by bench/sta.sh: docker build -t presage-opensta tools/opensta
FROM ubuntu:24.04@sha256:168a88cc61bdd95c8f871e3903d4e0a525e340c2b28a70dadd6d1503ecc7c391
ARG DEBIAN_FRONTEND=noninteractive
RUN apt-get update && apt-get install -y --no-install-recommends \
    ca-certificates git wget cmake make g++ tcl-dev tcl-tclreadline swig bison flex libfl-dev \
    automake autotools-dev libeigen3-dev libfmt-dev zlib1g-dev && rm -rf /var/lib/apt/lists/*
WORKDIR /opt
RUN wget -q https://github.com/davidkebo/cudd/releases/download/v3.0.0/cudd-3.0.0.tar.gz && \
    echo "b8e966b4562c96a03e7fbea239729587d7b395d53cadcc39a7203b49cf7eeb69  cudd-3.0.0.tar.gz" | sha256sum -c && \
    tar -xf cudd-3.0.0.tar.gz && rm cudd-3.0.0.tar.gz && \
    cd cudd-3.0.0 && ./configure && make -j"$(nproc)"
ARG OPENSTA_COMMIT=99c460bc9382c877ee910987abdd2036d0578e95
RUN git clone https://github.com/parallaxsw/OpenSTA && cd OpenSTA && git checkout "$OPENSTA_COMMIT" && \
    mkdir build && cd build && cmake -DCUDD_DIR=/opt/cudd-3.0.0 .. && make -j"$(nproc)"
ENTRYPOINT ["/opt/OpenSTA/build/sta"]
