"""Read-only parsers for the APK parts that check_champions_play_clean.py verifies: ELF, DEX and binary XML.

Standard library only. Anything malformed or unsupported raises FormatError, so callers fail closed.
"""

from __future__ import annotations

import functools
import struct
import xml.etree.ElementTree as ET
from collections.abc import Iterator
from typing import NamedTuple


class FormatError(ValueError):
    pass


def _fail_closed(parse):
    @functools.wraps(parse)
    def wrapper(*args):
        try:
            return parse(*args)
        except (struct.error, IndexError, UnicodeDecodeError) as exc:
            raise FormatError(f"malformed or truncated data: {exc}") from exc
    return wrapper


def _cstring(data: bytes, at: int) -> bytes:
    end = data.find(b"\0", at)
    if at < 0 or end < 0:
        raise FormatError("unterminated string")
    return data[at:end]


# --- ELF ---------------------------------------------------------------------------------------

class Segment(NamedTuple):
    offset: int
    vaddr: int
    filesz: int
    align: int
    memsz: int
    flags: int


class Symbol(NamedTuple):
    """One dynamic symbol. [executable] is true when its address lies in a PT_LOAD segment with PF_X."""
    name: str
    info: int
    other: int
    shndx: int
    value: int
    executable: bool

    @property
    def defined(self) -> bool:
        return self.shndx != 0

    @property
    def type(self) -> int:
        return self.info & 0xF

    @property
    def bind(self) -> int:
        return self.info >> 4

    @property
    def visibility(self) -> int:
        return self.other & 0x3


class Elf(NamedTuple):
    machine: int
    loads: list[Segment]
    soname: str | None
    needed: list[str]
    symbols: list[Symbol]


@_fail_closed
def parse_elf(data: bytes) -> Elf:
    """Parse a 64-bit little-endian shared object the way the dynamic linker sees it (no section headers)."""
    if data[:4] != b"\x7fELF":
        raise FormatError("not an ELF file")
    if data[4:6] != b"\x02\x01":
        raise FormatError("not a 64-bit little-endian ELF file")
    kind, machine = struct.unpack_from("<HH", data, 16)
    if kind != 3:
        raise FormatError("not a shared object")
    phoff = struct.unpack_from("<Q", data, 32)[0]
    phentsize, phnum = struct.unpack_from("<HH", data, 54)
    loads, dynamic = [], None
    for i in range(phnum):
        ptype, flags, offset, vaddr, _, filesz, memsz, align = struct.unpack_from("<IIQQQQQQ", data, phoff + i * phentsize)
        if ptype == 1:  # PT_LOAD
            loads.append(Segment(offset, vaddr, filesz, align, memsz, flags))
        elif ptype == 2:  # PT_DYNAMIC
            dynamic = Segment(offset, vaddr, filesz, align, memsz, flags)
    if not loads or dynamic is None:
        raise FormatError("no PT_LOAD or PT_DYNAMIC segment")

    def at(vaddr: int) -> int:
        for s in loads:
            if s.vaddr <= vaddr < s.vaddr + s.filesz:
                return vaddr - s.vaddr + s.offset
        raise FormatError(f"address {vaddr:#x} is not in a loaded segment")

    tags: dict[int, list[int]] = {}
    for pos in range(at(dynamic.vaddr), at(dynamic.vaddr) + dynamic.filesz, 16):
        tag, value = struct.unpack_from("<QQ", data, pos)
        if tag == 0:
            break
        tags.setdefault(tag, []).append(value)
    missing = [name for name, tag in (("DT_STRTAB", 5), ("DT_SYMTAB", 6), ("DT_GNU_HASH", 0x6FFFFEF5)) if tag not in tags]
    if missing:
        raise FormatError(f"missing {', '.join(missing)}")
    strtab, symtab, gnu_hash = at(tags[5][0]), at(tags[6][0]), at(tags[0x6FFFFEF5][0])

    def name(offset: int) -> str:
        return _cstring(data, strtab + offset).decode("utf-8")

    # DT_GNU_HASH bounds the symbol table: the last chain ends at the last exported symbol.
    nbuckets, first, bloom, _ = struct.unpack_from("<IIII", data, gnu_hash)
    buckets = gnu_hash + 16 + 8 * bloom
    last = max(struct.unpack_from(f"<{nbuckets}I", data, buckets), default=0)
    count = first
    if last >= first:
        while not struct.unpack_from("<I", data, buckets + 4 * nbuckets + 4 * (last - first))[0] & 1:
            last += 1
        count = last + 1
    symbols = []
    for i in range(1, count):
        st_name, info, other, shndx, value, _ = struct.unpack_from("<IBBHQQ", data, symtab + 24 * i)
        # Reserved section indexes such as SHN_ABS are not addresses in a segment.
        executable = 0 < shndx < 0xFF00 and any(
            s.flags & 1 and s.vaddr <= value < s.vaddr + s.memsz for s in loads)
        symbols.append(Symbol(name(st_name), info, other, shndx, value, executable))
    return Elf(machine, loads, name(tags[14][0]) if 14 in tags else None, [name(v) for v in tags.get(1, [])], symbols)


# --- DEX ---------------------------------------------------------------------------------------

def _opcode_widths() -> list[int]:
    """Instruction length in 16-bit units per opcode; 0 marks an unused opcode."""
    widths = [0] * 256
    for first, last, width in (
        (0x00, 0x01, 1), (0x02, 0x02, 2), (0x03, 0x03, 3), (0x04, 0x04, 1), (0x05, 0x05, 2), (0x06, 0x06, 3),
        (0x07, 0x07, 1), (0x08, 0x08, 2), (0x09, 0x09, 3), (0x0A, 0x12, 1), (0x13, 0x13, 2), (0x14, 0x14, 3),
        (0x15, 0x16, 2), (0x17, 0x17, 3), (0x18, 0x18, 5), (0x19, 0x1A, 2), (0x1B, 0x1B, 3), (0x1C, 0x1C, 2),
        (0x1D, 0x1E, 1), (0x1F, 0x20, 2), (0x21, 0x21, 1), (0x22, 0x23, 2), (0x24, 0x26, 3), (0x27, 0x28, 1),
        (0x29, 0x29, 2), (0x2A, 0x2C, 3), (0x2D, 0x3D, 2), (0x44, 0x6D, 2), (0x6E, 0x72, 3), (0x74, 0x78, 3),
        (0x7B, 0x8F, 1), (0x90, 0xAF, 2), (0xB0, 0xCF, 1), (0xD0, 0xE2, 2), (0xFA, 0xFB, 4), (0xFC, 0xFD, 3),
        (0xFE, 0xFF, 2),
    ):
        widths[first:last + 1] = [width] * (last + 1 - first)
    return widths


OPCODE_WIDTHS = _opcode_widths()


class Call(NamedTuple):
    """One invoke instruction. [constant] is its only argument when that is provably a string literal."""
    caller: str
    method: str
    constant: str | None


def _signed(value: int, bits: int) -> int:
    return value - (1 << bits) if value >> (bits - 1) else value


class Dex:
    @_fail_closed
    def __init__(self, data: bytes):
        if data[:4] != b"dex\n" or data[4:8] not in (b"035\0", b"037\0", b"038\0", b"039\0", b"040\0"):
            raise FormatError("not a supported DEX file")
        file_size, header_size, endian = struct.unpack_from("<III", data, 32)
        if file_size != len(data) or header_size != 0x70 or endian != 0x12345678:
            raise FormatError("inconsistent DEX header")
        self.data = data
        self._map_off = struct.unpack_from("<I", data, 52)[0]
        (nstrings, strings, ntypes, types, _, _, _, _, nmethods, methods, nclasses, classes) = struct.unpack_from("<12I", data, 56)
        self.strings = [self._string(o) for o in struct.unpack_from(f"<{nstrings}I", data, strings)]
        self.types = [self.strings[i] for i in struct.unpack_from(f"<{ntypes}I", data, types)]
        self.methods = []
        for i in range(nmethods):
            cls, _, name = struct.unpack_from("<HHI", data, methods + 8 * i)
            self.methods.append(f"{self.types[cls]}->{self.strings[name]}")
        self._classes = [struct.unpack_from("<8I", data, classes + 32 * i) for i in range(nclasses)]

    def _uleb(self, at: int) -> tuple[int, int]:
        value = shift = 0
        while True:
            byte = self.data[at]
            at += 1
            value |= (byte & 0x7F) << shift
            shift += 7
            if not byte & 0x80:
                return value, at
            if shift > 28:
                raise FormatError("invalid LEB128 value")

    def _string(self, at: int) -> str:
        # MUTF-8. Every name the guard looks for is ASCII, so lossy decoding of the rest is fine.
        return _cstring(self.data, self._uleb(at)[1]).decode("utf-8", errors="replace")

    @_fail_closed
    def method_handles(self) -> list[str]:
        """Methods referenced by method handles, which can call them without an invoke instruction."""
        found = []
        for i in range(struct.unpack_from("<I", self.data, self._map_off)[0]):
            kind, _, count, offset = struct.unpack_from("<HHII", self.data, self._map_off + 4 + 12 * i)
            for j in range(count if kind == 0x0008 else 0):
                handle, _, target = struct.unpack_from("<HHH", self.data, offset + 8 * j)
                if handle >= 4:  # 0..3 are field accessors
                    found.append(self.methods[target])
        return found

    @_fail_closed
    def calls(self) -> list[Call]:
        return [call for cls in self._classes for call in self._class_calls(cls)]

    def _class_calls(self, class_def: tuple[int, ...]) -> Iterator[Call]:
        at = class_def[6]
        if not at:
            return
        sizes = []
        for _ in range(4):
            size, at = self._uleb(at)
            sizes.append(size)
        for _ in range(2 * (sizes[0] + sizes[1])):  # fields: index, access flags
            _, at = self._uleb(at)
        for _ in range(sizes[2] + sizes[3]):  # methods: index, access flags, code offset
            _, at = self._uleb(at)
            _, at = self._uleb(at)
            code, at = self._uleb(at)
            if code:
                yield from self._code_calls(self.types[class_def[0]], code)

    def _code_calls(self, caller: str, code: int) -> Iterator[Call]:
        tries, _, size = struct.unpack_from("<HII", self.data, code + 6)
        units = struct.unpack_from(f"<{size}H", self.data, code + 16)
        starts, targets, switches = [], self._handlers(code + 16 + 2 * (size + size % 2 * (tries > 0)), tries), {}
        pc = 0
        while pc < size:
            unit = units[pc]
            if unit in (0x0100, 0x0200, 0x0300):  # switch and array payloads
                n = units[pc + 1]
                if unit == 0x0300:
                    pc += 4 + (n * (units[pc + 2] | units[pc + 3] << 16) + 1) // 2
                    continue
                first = pc + (4 if unit == 0x0100 else 2 + 2 * n)
                for i in range(first, first + 2 * n, 2):
                    targets.add(switches.get(pc, 0) + _signed(units[i] | units[i + 1] << 16, 32))
                pc = first + 2 * n
                continue
            op = unit & 0xFF
            if not OPCODE_WIDTHS[op]:
                raise FormatError(f"unknown opcode {op:#x} in {caller}")
            starts.append(pc)
            if op == 0x28:
                targets.add(pc + _signed(unit >> 8, 8))
            elif op == 0x29 or 0x32 <= op <= 0x3D:
                targets.add(pc + _signed(units[pc + 1], 16))
            elif op in (0x2A, 0x2B, 0x2C):
                target = pc + _signed(units[pc + 1] | units[pc + 2] << 16, 32)
                if op == 0x2A:
                    targets.add(target)
                else:
                    switches[target] = pc  # payloads follow the code, so this is known before one is read
            pc += OPCODE_WIDTHS[op]
        if pc != size:
            raise FormatError(f"instructions overrun their method in {caller}")
        previous = None
        for pc in starts:
            op = units[pc] & 0xFF
            if 0x6E <= op <= 0x72 or 0x74 <= op <= 0x78 or op in (0xFA, 0xFB):
                constant = None
                # Only `const-string vN; invoke {vN}` with no jump in between proves the argument.
                if 0x6E <= op <= 0x72 and units[pc] >> 12 == 1 and previous is not None and pc not in targets:
                    literal, register = units[previous] & 0xFF, units[previous] >> 8
                    if literal in (0x1A, 0x1B) and register == units[pc + 2] & 0xF:
                        high = units[previous + 2] << 16 if literal == 0x1B else 0
                        constant = self.strings[units[previous + 1] | high]
                yield Call(caller, self.methods[units[pc + 1]], constant)
            previous = pc

    def _handlers(self, at: int, tries: int) -> set[int]:
        """Entry addresses of every catch block."""
        found: set[int] = set()
        if not tries:
            return found
        count, at = self._uleb(at + 8 * tries)
        for _ in range(count):
            raw, end = self._uleb(at)
            size = _signed(raw, 7 * (end - at))  # sleb128: zero or negative means a catch-all follows
            at = end
            for _ in range(abs(size)):
                _, at = self._uleb(at)
                address, at = self._uleb(at)
                found.add(address)
            if size <= 0:
                address, at = self._uleb(at)
                found.add(address)
        return found


# --- Binary XML --------------------------------------------------------------------------------

def _string_pool(data: bytes, pool: int) -> list[str]:
    count, _, flags, start = struct.unpack_from("<IIII", data, pool + 8)
    out = []
    for i in range(count):
        at = pool + start + struct.unpack_from("<I", data, pool + 28 + 4 * i)[0]
        if flags & 0x100:  # UTF-8: character length, byte length, bytes
            at += 2 if data[at] & 0x80 else 1
            size = data[at]
            at += 1
            if size & 0x80:
                size = (size & 0x7F) << 8 | data[at]
                at += 1
            encoding = "utf-8"
        else:
            size = struct.unpack_from("<H", data, at)[0]
            at += 2
            if size & 0x8000:
                size = (size & 0x7FFF) << 16 | struct.unpack_from("<H", data, at)[0]
                at += 2
            size *= 2
            encoding = "utf-16-le"
        raw = data[at:at + size]
        if len(raw) != size:
            raise FormatError("truncated string pool")
        out.append(raw.decode(encoding))
    return out


@_fail_closed
def parse_axml(data: bytes) -> ET.Element:
    """Decode a compiled AndroidManifest.xml into the same tree ElementTree builds from the source form."""
    if struct.unpack_from("<HHI", data, 0) != (0x0003, 8, len(data)):
        raise FormatError("not a binary XML document")
    strings: list[str] | None = None
    root, stack = None, []
    at = 8
    while at < len(data):
        kind, header, size = struct.unpack_from("<HHI", data, at)
        if size < 8 or at + size > len(data):
            raise FormatError("invalid chunk size")
        if kind == 0x0001 and strings is None:
            strings = _string_pool(data, at)
        elif strings is None:
            raise FormatError("no string pool")
        elif kind == 0x0102:  # start element
            body = at + header
            _, tag, attr_start, attr_size, attr_count = struct.unpack_from("<IIHHH", data, body)
            attributes = {}
            for i in range(attr_count):
                ns, key, _, _, _, value_type, value = struct.unpack_from("<IIIHBBI", data, body + attr_start + i * attr_size)
                name = strings[key] if ns == 0xFFFFFFFF else f"{{{strings[ns]}}}{strings[key]}"
                if name in attributes:
                    raise FormatError(f"duplicate attribute {name}")
                if value_type == 0x03:
                    attributes[name] = strings[value]
                elif value_type == 0x12:
                    attributes[name] = "true" if value else "false"
                elif value_type == 0x10:
                    attributes[name] = str(_signed(value, 32))
                else:  # resource references and other types stay opaque
                    attributes[name] = f"@{value_type:#04x}/{value:#010x}"
            element = ET.Element(strings[tag], attributes)
            if stack:
                stack[-1].append(element)
            elif root is None:
                root = element
            else:
                raise FormatError("more than one root element")
            stack.append(element)
        elif kind == 0x0103:  # end element
            stack.pop()
        elif kind not in (0x0100, 0x0101, 0x0104, 0x0180):  # namespaces, text, resource id map
            raise FormatError(f"unknown chunk {kind:#06x}")
        at += size
    if root is None or stack:
        raise FormatError("unbalanced document")
    return root
