"""Two loopback-only Minecraft 26.4 clients for disposable, uncompressed CI servers."""
import asyncio
import io
import struct
import sys
import time
import uuid


# Protocol 778. Packet IDs come from Minecraft 26.4's generated reports/packets.json.
def varint(value):
    out = bytearray()
    while value >= 128:
        out.append(128 | (value & 127))
        value >>= 7
    return bytes(out) + bytes([value])


def string(text):
    encoded = text.encode("utf8")
    return varint(len(encoded)) + encoded


def read_id(stream):
    value = 0
    for shift in range(0, 35, 7):
        part = stream.read(1)[0]
        value |= (part & 127) << shift
        if part < 128:
            return value
    raise ValueError("Invalid packet ID")


class Client:
    def __init__(self, name):
        self.name = name
        self.ready = asyncio.Event()
        self.messages = []
        self.mention_sounds = 0

    def send(self, packet_id, payload=b""):
        body = varint(packet_id) + payload
        self.writer.write(varint(len(body)) + body)

    async def receive(self):
        size = 0
        for shift in range(0, 35, 7):
            part = (await self.reader.readexactly(1))[0]
            size |= (part & 127) << shift
            if part < 128:
                break
        if not 0 < size <= 2097151:
            raise ValueError(f"Bad frame length {size}")
        packet = io.BytesIO(await self.reader.readexactly(size))
        return read_id(packet), packet.read()

    async def run(self):
        self.reader, self.writer = await asyncio.open_connection("127.0.0.1", 25565)
        try:
            self.send(0, varint(778) + string("localhost") + struct.pack(">H", 25565) + varint(2))
            self.send(0, string(self.name) + uuid.uuid4().bytes)
            while True:
                kind, data = await self.receive()
                if kind == 2:  # login finished
                    self.send(3)
                    self.send(2, string("minecraft:brand") + string("vanilla"))
                    self.send(0, string("en_us") + bytes([2, 0, 1, 127, 1, 0, 1, 0]))
                    break
                if kind == 6 and data == b"\x00":
                    self.send(5)
                else:
                    raise RuntimeError(f"Unexpected login packet {kind}: {data[:160]!r}")
            while True:
                kind, data = await self.receive()
                if kind == 2:
                    raise RuntimeError(f"Configuration disconnect: {data[:256]!r}")
                if kind == 15:  # request known packs
                    self.send(7, varint(0))
                elif kind in (4, 5):  # keep-alive and Fabric configuration ping
                    self.send(kind, data)
                elif kind == 3:
                    self.send(3)
                    break
            while True:
                kind, data = await self.receive()
                if kind == 33:
                    raise RuntimeError(f"Play disconnect: {data[:256]!r}")
                if kind == 46:
                    self.send(28, data)
                elif kind == 12:
                    self.send(11, struct.pack(">f", 8.0))
                elif kind == 74:
                    # Confirm the initial absolute position, without the velocity vector.
                    pos = io.BytesIO(data)
                    teleport_id = read_id(pos)
                    xyz = pos.read(24)
                    pos.read(24)
                    rotations = pos.read(8)
                    self.send(0, varint(teleport_id) + xyz + rotations)
                    if not self.ready.is_set():
                        self.send(44)  # player loaded
                        self.ready.set()
                        print(self.name, "joined")
                elif kind in (34, 67, 125):
                    self.messages.append(data)
                elif kind in (119, 120):
                    # The fixture uses an unregistered key, so the sound is sent by name.
                    # Ambient and entity sounds have no bearing on the chat assertions.
                    if string("cloverchat:ci_mention") in data:
                        self.mention_sounds += 1
                    else:
                        print(self.name, "unrelated sound", kind, data[:48].hex())
        finally:
            self.writer.close()

    def chat(self, message):
        # Offline, no signature and no previously acknowledged signed messages.
        self.send(9, string(message) + struct.pack(">qq", int(time.time() * 1000), 0) + bytes(6))

    def count(self, marker):
        return sum(marker in packet for packet in self.messages)


async def exercise():
    one, two = Client("CloverOne"), Client("CloverTwo")
    async with asyncio.TaskGroup() as group:
        clients = [group.create_task(c.run()) for c in (one, two)]
        await asyncio.gather(one.ready.wait(), two.ready.wait())
        await asyncio.sleep(1)
        if "--reloaded" in sys.argv:
            one.chat("ReloadCheck CloverReload AllowedRule")
            for _ in range(40):
                if two.count(b"ReloadCheck"):
                    break
                await asyncio.sleep(0.1)
            for client in (one, two):
                assert client.count(b"C**********d") == 1
                assert client.count(b"CloverReload") == 0
                assert client.count(b"AllowedRule") == 1
            for task in clients:
                task.cancel()
            print("Live custom dictionary and whitelist verified after reload")
            return
        one.chat("LocalCheck @CloverTwo д&cу\u200bрак LegacyRule")
        one.chat("!GlobalCheck 🍀 pizdec")
        for _ in range(50):
            if two.mention_sounds and two.count(b"GlobalCheck"):
                break
            await asyncio.sleep(0.1)
        assert two.mention_sounds == 1, ("Delivered mention sound count", two.mention_sounds)
        one.chat("@test RestrictedCheck @CloverTwo б.л.я.т.ь")
        await asyncio.sleep(1)
        one.send(7, string("m CloverTwo PrivateCheck durak"))
        one.send(7, string("m CloverTwo CooldownCheck"))
        await asyncio.sleep(1)
        for marker, expected in [(b"LocalCheck", (1, 1)), (b"GlobalCheck", (1, 1)),
                                 (b"RestrictedCheck", (1, 0)), (b"PrivateCheck", (1, 1)),
                                 (b"CooldownCheck", (0, 0))]:
            counts = one.count(marker), two.count(marker)
            print(marker, counts)
            assert counts == expected, (marker, counts, [p[:160] for p in two.messages[-5:]])
        for client in (one, two):
            for expected in ["д***к", "L********e", "p****c", "d***k"]:
                assert client.count(expected.encode()) == 1, (client.name, expected, client.messages[-3:])
            for raw in ["LegacyRule", "pizdec", "durak"]:
                assert client.count(raw.encode()) == 0, (client.name, raw)
        assert one.count("б***ь".encode()) == 1 and two.count("б***ь".encode()) == 0
        print("Censor verified in local, global, restricted and private chat")
        # Force more than one 10-record writer batch before the reload.
        for n in range(8):
            two.chat(f"AuditBatch{n}")
            await asyncio.sleep(0.15)
        await asyncio.sleep(0.5)
        assert one.count(b"AuditBatch") == two.count(b"AuditBatch") == 8
        assert two.mention_sounds == 1, "A hidden group mention played a sound"
        assert two.count(b"RestrictedCheck") == 0, "Restricted chat was visible"
        for task in clients:
            task.cancel()
    print("Chat delivery, access, mentions, private messages and cooldown verified")


if __name__ == "__main__":
    asyncio.run(asyncio.wait_for(exercise(), 40))
