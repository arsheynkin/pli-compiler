# Mainframe data

By default `plic` holds data the way a workstation program would: characters are
ASCII (Latin-1), `FLOAT` is IEEE, and structures have no padding. Records written by
z/OS programs can be read as they are with these options:

| Option | `*PROCESS` | Effect |
|---|---|---|
| `--map=ibm` | `MAP(IBM)` | Structures are mapped by IBM's rules: `ALIGNED` items (the default for all but strings and pictures) on their halfword, fullword or doubleword, `UNALIGNED` bit strings packed into bits, and arrays of structures interleaved |
| `--ebcdic`, `--ebcdic=CP` | `DEFAULT(EBCDIC)`, `CODEPAGE(CP)` | Characters are held in EBCDIC: code page 037 by default, or 1140, 1047, 500 or 1148 |
| `--hexadec` | `DEFAULT(HEXADEC)` | `FLOAT` values are held in IBM's hexadecimal floating point; `FLOAT BIN(21)` takes 4 bytes |
| `--mainframe` | `MAINFRAME` | All three |

`MAP(IBM)` (and `MAP(PLIC)`, the default) and `MAINFRAME` are `plic`'s own `*PROCESS`
options; IBM's compilers always map structures their way. An option for one of the
three overrides `MAINFRAME`, wherever it is on the line:

```
plic --mainframe -r payroll.pli
*PROCESS MAINFRAME DEFAULT(IEEE);
```

In the IDE, **Run > Mainframe Data** compiles every program as `--mainframe`. The
example `examples/mainframe.pli` writes a file of employee records the way a z/OS
program would, shows the bytes of one, and reads them back.

* **Mapping:** IBM's pairing rules leave as little padding as they can. In
  `DCL 1 S, 2 C CHAR(1), 2 F FIXED BIN(31);`, the structure starts 3 bytes past a
  fullword, so `F` follows `C` at once and `STORAGE(S)` is 5. `STORAGE`, `LOCATION`,
  `BITLOCATION`, record I/O, `BASED` overlays and `ADDR` all follow the map
  (`tests/map_ibm.pli` maps the example structure of IBM's Language Reference).
  `UNION`s, and structures with `REFER` or `WIDECHAR` members, keep `plic`'s own layout.
* **EBCDIC:** characters are EBCDIC bytes wherever bytes are seen: record I/O,
  overlays, `UNSPEC`, `HEX`, `RANK`, `BYTE`, `COLLATE`, `HIGH` and `LOW`, hex constants
  (`'C1'X` is `'A'`), the XML built-ins, and the sort. Comparisons and sorts follow the
  EBCDIC order: lower case before upper case, letters before digits.
  Text in variables is still Unicode, and the console shows it as usual.
* **Files:** `CHARSET(EBCDIC|ASCII|ASIS)`, in the title or `ENVIRONMENT`, says how a
  file's characters are held. A text file is ASCII unless it says `CHARSET(EBCDIC)`
  (an EBCDIC text file in code page 037, or that of `DEFAULT(EBCDIC)`: lines end
  with NL, `'15'X`). Records of bytes (`TYPE(FIXED)`,
  the length prefixes below, `REGIONAL`, `INDEXED`) are as in storage. `TYPE(LLZZ)`
  reads and writes records with a 4-byte RDW (the length, counting the RDW, and two
  zero bytes), as variable-length records come from z/OS. `TYPE(LL)` has a 2-byte
  length that counts itself, `TYPE(VARMS)` a 2-byte big-endian length that does not,
  and `TYPE(VARLS)` the same little-endian. These four also work without the options
  above.
* `DEFAULT(EBCDIC)` and `DEFAULT(HEXADEC)` take effect for the whole program as the
  main procedure was compiled. Collation is EBCDIC even for files of ASCII text,
  which the sort translates.
