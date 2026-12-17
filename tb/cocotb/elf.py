"""Just enough ELF32 (little-endian) reading for the testbench: loadable
segments and the symbol table."""

import struct


class Elf:
    def __init__(self, path):
        data = open(path, "rb").read()
        if data[:4] != b"\x7fELF" or data[4] != 1 or data[5] != 1:
            raise ValueError(f"{path}: not a little-endian ELF32 file")
        (self.entry, phoff, shoff) = struct.unpack_from("<III", data, 24)
        (phentsize, phnum, shentsize, shnum) = struct.unpack_from("<HHHH", data, 42)

        self.segments = []  # (address, bytes), memory size included as zeros
        for i in range(phnum):
            p_type, p_offset, p_vaddr, _, p_filesz, p_memsz = struct.unpack_from(
                "<IIIIII", data, phoff + i * phentsize)
            if p_type == 1:  # PT_LOAD
                body = data[p_offset:p_offset + p_filesz] + bytes(p_memsz - p_filesz)
                self.segments.append((p_vaddr, body))

        sections = [struct.unpack_from("<IIIIIIIIII", data, shoff + i * shentsize)
                    for i in range(shnum)]
        self.symbols = {}
        for sh in sections:
            if sh[1] != 2:  # SHT_SYMTAB
                continue
            strtab = sections[sh[6]]
            str_off = strtab[4]
            for j in range(sh[5] // 16):
                st_name, st_value = struct.unpack_from("<II", data, sh[4] + j * 16)
                end = data.index(b"\0", str_off + st_name)
                name = data[str_off + st_name:end].decode()
                if name:
                    self.symbols[name] = st_value
