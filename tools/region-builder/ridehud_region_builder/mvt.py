import gzip
import struct
from collections.abc import Iterator
from dataclasses import dataclass, field
from functools import lru_cache

Scalar = str | int | float | bool
EXTENT = 4096


@lru_cache(maxsize=4096)
def varint(n: int) -> bytes:
    if not 0 <= n < 1 << 64:
        raise ValueError("varint outside uint64 range")
    data = bytearray()
    while n >= 128:
        data.append(128 | (n & 127))
        n >>= 7
    data.append(n)
    return bytes(data)


def _read(data: bytes, pos: int) -> tuple[int, int]:
    n = 0
    for shift in range(0, 64, 7):
        if pos >= len(data):
            raise ValueError("truncated varint")
        b = data[pos]
        pos += 1
        n |= (b & 127) << shift
        if b < 128 and n < 1 << 64:
            return n, pos
    raise ValueError("oversized varint")


def _packed(data: bytes) -> Iterator[int]:
    pos = 0
    while pos < len(data):
        n, pos = _read(data, pos)
        yield n


def zigzag(n: int) -> int:
    return 2 * n if n >= 0 else -2 * n - 1


def unzigzag(n: int) -> int:
    return (n >> 1) ^ -(n & 1)


def _fields(data: bytes) -> Iterator[tuple[int, bytes | int]]:
    pos = 0
    while pos < len(data):
        tag, pos = _read(data, pos)
        wire = tag & 7
        if not tag >> 3:
            raise ValueError("invalid field number")
        if wire == 0:
            value, pos = _read(data, pos)
            yield tag, value
            continue
        if wire == 2:
            size, pos = _read(data, pos)
        elif wire in (1, 5):
            size = 8 if wire == 1 else 4
        else:
            raise ValueError("invalid wire type")
        if pos + size > len(data):
            raise ValueError("truncated field")
        yield tag, data[pos:pos + size]
        pos += size


def _blob(tag: int, data: bytes) -> bytes:
    return bytes([tag]) + varint(len(data)) + data


def encode_value(value: Scalar) -> bytes:
    if isinstance(value, str):
        return _blob(10, value.encode())
    if isinstance(value, bool):
        return b"\x38" + varint(int(value))
    if isinstance(value, float):
        return b"\x19" + struct.pack("<d", value)
    return b"\x30" + varint(zigzag(value))


@lru_cache(maxsize=4096)
def decode_value(raw: bytes) -> Scalar:
    for tag, value in _fields(raw):
        if tag == 10:
            return value.decode()
        if tag in (21, 25):
            return struct.unpack("<f" if tag == 21 else "<d", value)[0]
        if tag == 32:
            return value if value < 1 << 63 else value - (1 << 64)
        if tag == 40:
            return value
        if tag == 48:
            return unzigzag(value)
        if tag == 56:
            return bool(value)
    raise ValueError("empty MVT value")


@dataclass(slots=True)
class Feature:
    type: int
    geometry: bytes
    # Raw Value messages preserve numeric widths and avoid decoding discarded translations.
    attrs: dict[str, bytes]
    id: int | None = None

    def get(self, key: str) -> Scalar | None:
        return decode_value(self.attrs[key]) if key in self.attrs else None

    def points(self) -> Iterator[tuple[int, int]]:
        if self.type != 1:
            return
        commands = iter(_packed(self.geometry))
        command = next(commands, 0)
        if command & 7 != 1:
            raise ValueError("expected point MoveTo")
        x = y = 0
        for _ in range(command >> 3):
            dx, dy = next(commands, None), next(commands, None)
            if dx is None or dy is None:
                raise ValueError("incomplete point")
            x += unzigzag(dx)
            y += unzigzag(dy)
            yield x, y


@dataclass
class Layer:
    name: str
    features: list[Feature] = field(default_factory=list)
    extent: int = EXTENT
    version: int = 2

    def add_point(self, x: int, y: int, attrs: dict[str, Scalar]) -> None:
        geometry = b"\x09" + varint(zigzag(x)) + varint(zigzag(y))
        self.features.append(Feature(1, geometry, {k: encode_value(v) for k, v in attrs.items()}))

    def encode(self) -> bytes:
        keys, values = {}, {}
        data = bytearray(_blob(10, self.name.encode()))
        for feature in self.features:
            item = bytearray()
            if feature.id is not None:
                item += b"\x08" + varint(feature.id)
            tags = bytearray()
            for key, value in feature.attrs.items():
                tags += varint(keys.setdefault(key, len(keys)))
                tags += varint(values.setdefault(value, len(values)))
            if tags:
                item += _blob(18, tags)
            item += b"\x18" + varint(feature.type)
            item += _blob(34, feature.geometry)
            data += _blob(18, item)
        for key in keys:
            data += _blob(26, key.encode())
        for value in values:
            data += _blob(34, value)
        data += b"\x28" + varint(self.extent) + b"\x78" + varint(self.version)
        return _blob(26, data)


def _feature(data: bytes, keys: list[str], values: list[bytes]) -> Feature:
    fid, kind, geometry = None, 0, b""
    tags = []
    for tag, value in _fields(data):
        if tag == 8:
            fid = value
        elif tag == 18:
            tags.extend(_packed(value))
        elif tag == 16:
            tags.append(value)
        elif tag == 24:
            kind = value
        elif tag == 34:
            geometry += value
        elif tag == 32:
            geometry += varint(value)
    if len(tags) % 2:
        raise ValueError("unpaired feature tags")
    try:
        attrs = {keys[tags[i]]: values[tags[i + 1]] for i in range(0, len(tags), 2)}
    except IndexError as exc:
        raise ValueError("invalid feature tag index") from exc
    return Feature(kind, geometry, attrs, fid)


def decode(data: bytes, sizes: dict[str, int] | None = None) -> dict[str, Layer]:
    if data.startswith(b"\x1f\x8b"):
        data = gzip.decompress(data)
    layers = {}
    for tag, raw in _fields(data):
        if tag != 26:
            continue
        keys, values, features = [], [], []
        layer = Layer("")
        for field_tag, value in _fields(raw):
            if field_tag == 10:
                layer.name = value.decode()
            elif field_tag == 18:
                features.append(value)
            elif field_tag == 26:
                keys.append(value.decode())
            elif field_tag == 34:
                values.append(value)
            elif field_tag == 40:
                layer.extent = value
            elif field_tag == 120:
                layer.version = value
        if not layer.name or layer.name in layers or not layer.extent:
            raise ValueError("invalid MVT layer")
        layer.features = [_feature(feature, keys, values) for feature in features]
        layers[layer.name] = layer
        if sizes is not None:
            sizes[layer.name] = 1 + len(varint(len(raw))) + len(raw)
    return layers


def encode(layers: dict[str, Layer]) -> bytes:
    return gzip.compress(b"".join(layer.encode() for layer in layers.values()), compresslevel=6, mtime=0)
