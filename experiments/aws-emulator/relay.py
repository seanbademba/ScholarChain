"""Bounded TCP relay through Docker exec for a network-none emulator container."""
import os
import select
import socket
import subprocess
import threading
import time


# Docker exec has no TTY, so this conveys bytes without local TLS termination.
# The only argv passed to Bash is a verified numeric port from the fixed range.
CONTAINER_RELAY = """
exec 3<>"/dev/tcp/127.0.0.1/$1" || exit 1
cat <&3 &
reader=$!
trap 'kill "$reader" 2>/dev/null || true' EXIT
cat >&3
"""
MAX_CONNECTIONS = 8
CONNECTION_SECONDS = 20
BUFFER_BYTES = 65536


class LoopbackRelay:
    def __init__(self, docker_args, container, ports, env):
        self.docker_args = docker_args
        self.container = container
        self.ports = tuple(ports)
        self.env = env
        self.listeners = []
        self.acceptors = []
        self.workers = set()
        self.lock = threading.Lock()
        self.stop = threading.Event()
        self.slots = threading.BoundedSemaphore(MAX_CONNECTIONS)
        self.connections = 0
        self.transport_errors = 0

    def start(self):
        for port in self.ports:
            listener = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
            self.listeners.append(listener)
            listener.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            listener.bind(("127.0.0.1", port))
            listener.listen(MAX_CONNECTIONS)
            listener.settimeout(0.2)
            acceptor = threading.Thread(target=self._accept, args=(listener, port), daemon=True)
            self.acceptors.append(acceptor)
            acceptor.start()

    def addresses(self):
        return [listener.getsockname() for listener in self.listeners]

    def close(self):
        self.stop.set()
        for listener in self.listeners:
            listener.close()
        for acceptor in self.acceptors:
            acceptor.join(timeout=1)
        with self.lock:
            workers = tuple(self.workers)
        deadline = time.monotonic() + 4
        for worker in workers:
            worker.join(timeout=max(0, deadline - time.monotonic()))
        return all(not thread.is_alive() for thread in (*self.acceptors, *workers))

    def _accept(self, listener, port):
        while not self.stop.is_set():
            try:
                client, address = listener.accept()
            except socket.timeout:
                continue
            except OSError:
                return
            if address[0] != "127.0.0.1" or not self.slots.acquire(blocking=False):
                client.close()
                continue
            worker = threading.Thread(target=self._forward, args=(client, port), daemon=True)
            with self.lock:
                self.workers.add(worker)
                self.connections += 1
            worker.start()

    def _forward(self, client, port):
        try:
            with client, subprocess.Popen(
                [*self.docker_args, "exec", "--interactive", self.container,
                 "/bin/bash", "--noprofile", "--norc", "-c", CONTAINER_RELAY, "--", str(port)],
                env=self.env, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                stderr=subprocess.DEVNULL, start_new_session=True,
            ) as process:
                try:
                    self._pump(client, process)
                finally:
                    if process.poll() is None:
                        process.terminate()
                        try:
                            process.wait(timeout=1)
                        except subprocess.TimeoutExpired:
                            process.kill()
                            process.wait(timeout=1)
        except (OSError, subprocess.TimeoutExpired):
            with self.lock:
                self.transport_errors += 1
        finally:
            with self.lock:
                self.workers.discard(threading.current_thread())
            self.slots.release()

    def _pump(self, client, process):
        incoming = process.stdout.fileno()
        outgoing = process.stdin.fileno()
        client.setblocking(False)
        os.set_blocking(incoming, False)
        os.set_blocking(outgoing, False)
        to_client = b""
        to_container = b""
        source_closed = False
        deadline = time.monotonic() + CONNECTION_SECONDS
        while not self.stop.is_set() and time.monotonic() < deadline:
            readers = []
            writers = []
            if not source_closed and len(to_container) < BUFFER_BYTES:
                readers.append(client)
            if not source_closed and len(to_client) < BUFFER_BYTES:
                readers.append(incoming)
            if to_client:
                writers.append(client)
            if to_container:
                writers.append(outgoing)
            if not readers and not writers:
                return
            ready_in, ready_out, _ = select.select(readers, writers, [], 0.2)
            if client in ready_in:
                chunk = client.recv(BUFFER_BYTES - len(to_container))
                if not chunk:
                    return
                to_container += chunk
            if incoming in ready_in:
                chunk = os.read(incoming, BUFFER_BYTES - len(to_client))
                if not chunk:
                    source_closed = True
                    to_container = b""
                to_client += chunk
            if client in ready_out:
                to_client = to_client[client.send(to_client):]
            if outgoing in ready_out and to_container:
                to_container = to_container[os.write(outgoing, to_container):]
