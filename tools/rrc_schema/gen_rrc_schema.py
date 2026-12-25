#!/usr/bin/env python3
"""Generates the LTE RRC decoding schema and its test vectors for the app.

The app decodes a few LTE RRC messages (3GPP TS 36.331, ASN.1 unaligned PER) with a small
generic decoder, `UperDecoder.kt`, driven by a schema. This script writes that schema from
pycrate's compiled copy of the TS 36.331 ASN.1 module, so no message layout is typed in by
hand, and writes test vectors encoded by pycrate, so the Kotlin decoder is checked against
an independent implementation.

Usage (needs `pip install pycrate`; nothing else, no network access at run time):

    python3 tools/rrc_schema/gen_rrc_schema.py

Outputs, both committed:
    app/src/main/resources/com/flockyou/shannon/sdm/lte_rrc_schema.json
    app/src/test/resources/com/flockyou/shannon/sdm/lte_rrc_vectors.json

Schema: {"roots": {name: index}, "types": [node, ...]}; a node refers to another by index.
    ["int", lo, hi, ext]         lo / hi null when unbounded
    ["bool"]  ["null"]
    ["enum", [names], ext]       root values in value order
    ["bits", lo, hi, ext]        BIT STRING size bounds; hi null when unbounded
    ["octets", lo, hi, ext]      OCTET STRING size bounds
    ["seq", ext, [[name, type, optional], ...]]     root components only
    ["choice", ext, [[name, type], ...]]            root alternatives only
    ["seqof", lo, hi, ext, type]
    ["stop"]                     decoding ends here: the part after it is not needed
Extension additions (everything after "..." in a SEQUENCE or CHOICE) are not in the schema;
the decoder skips them by their length.

Vectors: {"cases": [{"root", "hex", "sha256", "tree"?}], "named": {name: hex}}. `named` holds
messages with chosen content (see `named_cases`). `sha256` is of the canonical text
of the decoded value (see `canon`); `tree` is that text, kept for the first cases only so a
failure can be read. The random seed is fixed: the output is reproducible.
"""
import hashlib
import json
import os
import random
import sys

from pycrate_asn1dir import RRCLTE

D = RRCLTE.EUTRA_RRC_Definitions
REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
SCHEMA_OUT = os.path.join(REPO, "app/src/main/resources/com/flockyou/shannon/sdm/lte_rrc_schema.json")
VECTORS_OUT = os.path.join(REPO, "app/src/test/resources/com/flockyou/shannon/sdm/lte_rrc_vectors.json")

# A second way through DL-DCCH-Message: the reconfiguration with its later-release extensions
# (secondary cell group of release 12, handover security of release 15). A root of its own, so
# that an extension that does not decode cannot cost the release 8 fields read through the first.
DCCH_EXT = "DL-DCCH-Message-extended"
ROOTS = {
    "BCCH-DL-SCH-Message": D.BCCH_DL_SCH_Message,
    "DL-DCCH-Message": D.DL_DCCH_Message,
    DCCH_EXT: D.DL_DCCH_Message,
}

# Paths (from a root, by component name; "*" is the element of a SEQUENCE OF) where decoding
# stops. Everything the app reads comes before these.
SI = "BCCH-DL-SCH-Message/message/c1/systemInformation/criticalExtensions/systemInformation-r8"
SIB1 = "BCCH-DL-SCH-Message/message/c1/systemInformationBlockType1"
DCCH = "DL-DCCH-Message/message/c1"
RECONF = DCCH + "/rrcConnectionReconfiguration/criticalExtensions/c1/rrcConnectionReconfiguration-r8"
STOPS = {
    SI + "/nonCriticalExtension",
    SI + "/sib-TypeAndInfo/*/sib8",
    SI + "/sib-TypeAndInfo/*/sib9",
    SI + "/sib-TypeAndInfo/*/sib10",
    SI + "/sib-TypeAndInfo/*/sib11",
    SIB1 + "/nonCriticalExtension",
    RECONF + "/nonCriticalExtension",
}
# DL-DCCH: the reconfiguration (handover security) and the handover out of LTE are decoded
# through the schema; release and security mode command are read by LteRrcParser directly
for _alt in D.DL_DCCH_MessageType._cont["c1"]._root:
    if _alt not in ("rrcConnectionReconfiguration", "mobilityFromEUTRACommand"):
        STOPS.add(DCCH + "/" + _alt)
    if _alt != "rrcConnectionReconfiguration":
        STOPS.add(DCCH_EXT + "/message/c1/" + _alt)
# r8 -> v890 -> v920 -> v1020 -> v1130 -> v1250 -> v1310 -> v1430 -> v1510 -> v1530; stop after it
RECONF_EXT = DCCH_EXT + "/message/c1/rrcConnectionReconfiguration/criticalExtensions/c1/rrcConnectionReconfiguration-r8"
STOPS.add(RECONF_EXT + "/nonCriticalExtension" * 10)

PREFERRED = {
    "c1", "systemInformation", "systemInformationBlockType1", "systemInformation-r8",
    "rrcConnectionReconfiguration", "rrcConnectionReconfiguration-r8", "mobilityFromEUTRACommand",
}


def on_stop_route(path):
    return any(s == path or s.startswith(path + "/") for s in STOPS)


def bounds(const, what):
    """(lo, hi, ext) of a value or size constraint; hi None when unbounded."""
    if const is None:
        return (0 if what == "size" else None), None, False
    lo = hi = None
    for r in const.root:
        rlo, rhi = (r, r) if isinstance(r, int) else (r.lb, r.ub)
        lo = rlo if lo is None or (rlo is not None and rlo < lo) else lo
        if rhi is None:
            hi = "inf"
        elif hi != "inf":
            hi = rhi if hi is None or rhi > hi else hi
    if lo is None and what == "size":
        lo = 0
    return lo, (None if hi == "inf" else hi), const.ext is not None


class Schema:
    def __init__(self):
        self.types = []
        self.index = {}
        self.cache = {}

    def intern(self, node):
        key = json.dumps(node, separators=(",", ":"))
        if key not in self.index:
            self.index[key] = len(self.types)
            self.types.append(node)
        return self.index[key]

    def build(self, obj, path):
        if path in STOPS:
            return self.intern(["stop"])
        cacheable = not on_stop_route(path)
        ref = obj._typeref.called if obj._typeref is not None else None
        ckey = (ref, obj.TYPE, id(obj) if ref is None else None)
        if cacheable and ref is not None and ckey in self.cache:
            return self.cache[ckey]
        t = obj.TYPE
        if t == "INTEGER":
            lo, hi, ext = bounds(obj._const_val, "value")
            node = ["int", lo, hi, ext]
        elif t == "BOOLEAN":
            node = ["bool"]
        elif t == "NULL":
            node = ["null"]
        elif t == "ENUMERATED":
            node = ["enum", list(obj._root), obj._ext is not None]
        elif t in ("BIT STRING", "OCTET STRING"):
            lo, hi, ext = bounds(obj._const_sz, "size")
            node = ["bits" if t == "BIT STRING" else "octets", lo, hi, ext]
        elif t == "SEQUENCE":
            ext_names = set(obj._ext or [])
            fields = []
            for name, comp in obj._cont.items():
                if name in ext_names:
                    continue
                optional = name in obj._root_opt
                fields.append([name, self.build(comp, path + "/" + name), optional])
            node = ["seq", obj._ext is not None, fields]
        elif t == "CHOICE":
            alts = [[name, self.build(obj._cont[name], path + "/" + name)] for name in obj._root]
            node = ["choice", obj._ext is not None, alts]
        elif t == "SEQUENCE OF":
            lo, hi, ext = bounds(obj._const_sz, "size")
            node = ["seqof", lo, hi, ext, self.build(obj._cont, path + "/*")]
        else:
            raise SystemExit("type not supported by the schema: %s at %s" % (t, path))
        idx = self.intern(node)
        if cacheable and ref is not None:
            self.cache[ckey] = idx
        return idx


# ---- random values (root and extension components alike: the decoder has to skip the latter)

class Skip(Exception):
    pass


def rand_value(obj, rng, depth, path, avoid_stops):
    t = obj.TYPE
    if t == "INTEGER":
        lo, hi, _ = bounds(obj._const_val, "value")
        lo = -5 if lo is None else lo
        hi = lo + 300 if hi is None else hi
        return rng.choice([lo, hi, rng.randint(lo, hi)])
    if t == "BOOLEAN":
        return rng.random() < 0.5
    if t == "NULL":
        return 0
    if t == "ENUMERATED":
        return rng.choice(list(obj._root))
    if t in ("BIT STRING", "OCTET STRING"):
        if getattr(obj, "_const_cont", None) is not None:
            raise Skip()  # contained type: needs a valid inner encoding, not random bits
        lo, hi, _ = bounds(obj._const_sz, "size")
        hi = min(lo + 12, 40) if hi is None else min(hi, lo + 24)
        n = rng.randint(lo, hi)
        if t == "BIT STRING":
            return (rng.getrandbits(n) if n else 0, n)
        return bytes(rng.getrandbits(8) for _ in range(n))
    if t == "SEQUENCE":
        ext_names = set(obj._ext or [])
        val = {}
        for name, comp in obj._cont.items():
            p = path + "/" + name
            if avoid_stops and p in STOPS:
                if name in obj._root_opt:
                    continue
                raise Skip()
            optional = comp._opt or comp._def is not None
            if name in ext_names:
                # extension additions: sometimes, and never deep inside
                if depth > 3 or rng.random() > 0.2:
                    continue
            elif optional and rng.random() < (0.35 if depth < 6 else 0.8):
                continue
            try:
                val[name] = rand_value(comp, rng, depth + 1, p, avoid_stops)
            except Skip:
                if name in ext_names or optional:
                    continue
                raise
        return val
    if t == "CHOICE":
        names = list(obj._root)
        rng.shuffle(names)
        # Mostly take the alternatives that lead to the messages the app reads
        if rng.random() < 0.92:
            names.sort(key=lambda n: n not in PREFERRED)
        for name in names:
            p = path + "/" + name
            if avoid_stops and p in STOPS:
                continue
            try:
                return (name, rand_value(obj._cont[name], rng, depth + 1, p, avoid_stops))
            except Skip:
                continue
        raise Skip()
    if t == "SEQUENCE OF":
        lo, hi, _ = bounds(obj._const_sz, "size")
        hi = lo + 2 if hi is None else min(hi, lo + (2 if depth < 5 else 1))
        return [rand_value(obj._cont, rng, depth + 1, path + "/*", avoid_stops) for _ in range(rng.randint(lo, hi))]
    raise Skip()


# ---- canonical text of a decoded value: the same rules are implemented in UperDecoderTest.canonical

def canon(obj, val, path):
    """Root components only; stops at a STOP path by raising StopIteration with the text so far."""
    t = obj.TYPE
    if t == "INTEGER":
        return str(val)
    if t == "BOOLEAN":
        return "true" if val else "false"
    if t == "NULL":
        return "null"
    if t == "ENUMERATED":
        return '"%s"' % val
    if t == "BIT STRING":
        uint, n = val
        return '"b:%s"' % (format(uint, "0%db" % n) if n else "")
    if t == "OCTET STRING":
        return '"h:%s"' % val.hex()
    if t == "SEQUENCE":
        ext_names = set(obj._ext or [])
        parts = []
        for name, comp in obj._cont.items():
            if name in ext_names or name not in val:
                continue
            parts.append('"%s":%s' % (name, canon(comp, val[name], path + "/" + name)))
        return "{" + ",".join(parts) + "}"
    if t == "CHOICE":
        name, inner = val
        if name not in obj._root:
            return '{"$":"?"}'
        return '{"$":"%s","v":%s}' % (name, canon(obj._cont[name], inner, path + "/" + name))
    if t == "SEQUENCE OF":
        return "[" + ",".join(canon(obj._cont, v, path + "/*") for v in val) + "]"
    raise SystemExit("canon: " + t)


def make_cases(rng):
    cases = []

    def add(root_name, val, keep_tree):
        obj = ROOTS[root_name]
        try:
            obj.set_val(val)
            data = obj.to_uper()
            decoded = obj.get_val()
        except Exception:
            return False
        text = canon(obj, decoded, root_name)
        case = {"root": root_name, "hex": data.hex(), "sha256": hashlib.sha256(text.encode()).hexdigest()}
        if keep_tree:
            case["tree"] = text
        cases.append(case)
        return True

    plans = [("BCCH-DL-SCH-Message", 260), ("DL-DCCH-Message", 160), (DCCH_EXT, 120)]
    for root_name, count in plans:
        made = attempts = 0
        while made < count and attempts < count * 40:
            attempts += 1
            try:
                val = rand_value(ROOTS[root_name], rng, 0, root_name, avoid_stops=True)
            except Skip:
                continue
            if add(root_name, val, keep_tree=made < 12):
                made += 1
        if made < count:
            raise SystemExit("only %d of %d cases for %s" % (made, count, root_name))
    return cases


def named_cases(rng):
    """Messages with chosen content, for the tests of what the app reads out of them."""
    def rv(obj, path):
        while True:
            try: return rand_value(obj, rng, 0, path, True)
            except Skip: pass
    def enc(root, val):
        o = ROOTS[root]; o.set_val(val); return o.to_uper().hex()
    def si(*sibs):
        return enc("BCCH-DL-SCH-Message", {'message': ('c1', ('systemInformation', {'criticalExtensions': ('systemInformation-r8', {'sib-TypeAndInfo': list(sibs)})}))})
    def sib3(prio):
        v = rv(D.SystemInformationBlockType3, 'x'); v['cellReselectionServingFreqInfo']['cellReselectionPriority'] = prio; return ('sib3', v)
    def sib7(*prios):
        v = rv(D.SystemInformationBlockType7, 'x'); l=[]
        for p in prios:
            e = rv(D.CarrierFreqsInfoGERAN, 'x')
            if p is None: e['commonInfo'].pop('cellReselectionPriority', None)
            else: e['commonInfo']['cellReselectionPriority'] = p
            l.append(e)
        v['carrierFreqsInfoList'] = l; return ('sib7', v)
    def sib6(fdd, tdd=()):
        v = rv(D.SystemInformationBlockType6, 'x')
        v.pop('carrierFreqListUTRA-FDD', None); v.pop('carrierFreqListUTRA-TDD', None)
        def mk(T, p):
            e = rv(T, 'x')
            if p is None: e.pop('cellReselectionPriority', None)
            else: e['cellReselectionPriority'] = p
            return e
        if fdd: v['carrierFreqListUTRA-FDD'] = [mk(D.CarrierFreqUTRA_FDD, p) for p in fdd]
        if tdd: v['carrierFreqListUTRA-TDD'] = [mk(D.CarrierFreqUTRA_TDD, p) for p in tdd]
        return ('sib6', v)
    def sib1(cell, *mapping):
        v = rv(D.SystemInformationBlockType1, 'BCCH-DL-SCH-Message/message/c1/systemInformationBlockType1')
        v['cellAccessRelatedInfo']['cellIdentity'] = (cell, 28)
        v['schedulingInfoList'] = [{'si-Periodicity': 'rf16', 'sib-MappingInfo': []}] + [{'si-Periodicity': 'rf32', 'sib-MappingInfo': list(m)} for m in mapping]
        return enc("BCCH-DL-SCH-Message", {'message': ('c1', ('systemInformationBlockType1', v))})
    def reconf(sec, extra=True):
        v = {}
        if extra:
            v['measConfig'] = rv(D.MeasConfig, 'x'); v['mobilityControlInfo'] = rv(D.MobilityControlInfo, 'x')
            v['dedicatedInfoNASList'] = [b'\x07\x41\x02', b'\x27\x00']
            v['radioResourceConfigDedicated'] = rv(D.RadioResourceConfigDedicated, 'x')
        if sec is not None: v['securityConfigHO'] = {'handoverType': sec}
        return enc("DL-DCCH-Message", {'message': ('c1', ('rrcConnectionReconfiguration', {'rrc-TransactionIdentifier': 1, 'criticalExtensions': ('c1', ('rrcConnectionReconfiguration-r8', v))}))})
    def reconf_ext(v1250=None, v1530=None, sec=None):
        """A reconfiguration whose extension chain reaches the given release's fields."""
        chain = dict(v1530 or {})
        if v1530 is not None:
            for _ in range(4): chain = {'nonCriticalExtension': chain}  # v1510, v1430, v1310, v1250
        chain.update(v1250 or {})
        for _ in range(5): chain = {'nonCriticalExtension': chain}      # v1130, v1020, v920, v890, r8
        if sec is not None: chain['securityConfigHO'] = {'handoverType': sec}
        return enc("DL-DCCH-Message", {'message': ('c1', ('rrcConnectionReconfiguration', {'rrc-TransactionIdentifier': 1, 'criticalExtensions': ('c1', ('rrcConnectionReconfiguration-r8', chain))}))})
    def scg(alg):
        mci = {'t307-r12': 'ms500'}
        if alg is not None: mci['cipheringAlgorithmSCG-r12'] = alg
        return {'scg-Configuration-r12': ('setup', {'scg-ConfigPartSCG-r12': {'mobilityControlInfoSCG-r12': mci}})}
    def alg15(c, i): return {'cipheringAlgorithm': c, 'integrityProtAlgorithm': i}
    def ho15(kind, c, i):
        v = {'securityAlgorithmConfig-r15': alg15(c, i), 'nextHopChainingCount-r15': 2}
        if kind == 'intra5GC': v['keyChangeIndicator-r15'] = False
        if kind == 'epc-To5GC': v = {'securityAlgorithmConfig-r15': alg15(c, i), 'nas-Container-r15': b'\x01\x02'}
        return {'securityConfigHO-v1530': {'handoverType-v1530': (kind, v)}}
    def sib5(*prios):
        v = {'interFreqCarrierFreqList': []}
        for p in prios:
            e = rv(D.InterFreqCarrierFreqInfo, 'x')
            if p is None: e.pop('cellReselectionPriority', None)
            else: e['cellReselectionPriority'] = p
            v['interFreqCarrierFreqList'].append(e)
        return ('sib5', v)
    def sib1_plmns(cell, *plmns):
        """plmns: (mcc or None, mnc), as digit strings."""
        def digits(t): return [int(d) for d in t]
        l = []
        for mcc, mnc in plmns:
            identity = {'mnc': digits(mnc)}
            if mcc is not None: identity['mcc'] = digits(mcc)
            l.append({'plmn-Identity': identity, 'cellReservedForOperatorUse': 'notReserved'})
        v = rv(D.SystemInformationBlockType1, 'BCCH-DL-SCH-Message/message/c1/systemInformationBlockType1')
        v['cellAccessRelatedInfo']['plmn-IdentityList'] = l
        v['cellAccessRelatedInfo']['cellIdentity'] = (cell, 28)
        v['schedulingInfoList'] = [{'si-Periodicity': 'rf16', 'sib-MappingInfo': ['sibType3']}]
        return enc("BCCH-DL-SCH-Message", {'message': ('c1', ('systemInformationBlockType1', v))})
    def mob(ver, csfb, purpose):
        return enc("DL-DCCH-Message", {'message': ('c1', ('mobilityFromEUTRACommand', {'rrc-TransactionIdentifier': 2, 'criticalExtensions': ('c1', (ver, {'cs-FallbackIndicator': csfb, 'purpose': purpose}))}))})
    def ho(rat): return ('handover', {'targetRAT-Type': rat, 'targetRAT-MessageContainer': b'\x01\x02\x03\x04'})
    cco = ('cellChangeOrder', rv(D.CellChangeOrder, 'x'))
    return {
        'sib1_a_3_7': sib1(0x1234567, ['sibType3'], ['sibType5', 'sibType7']),
        'sib1_b_3': sib1(0x7654321, ['sibType3']),
        'sib1_c_none': sib1(0x0abcdef, ['sibType5']),
        'sib1_d_only2': sib1(0x0000001),
        'si_sib3_p6': si(sib3(6)),
        'si_sib3_p3': si(sib3(3)),
        'si_sib2_sib3_p5': si(('sib2', rv(D.SystemInformationBlockType2, 'x')), sib3(5)),
        'si_sib7_p7': si(sib7(1, 7)),
        'si_sib7_p2': si(sib7(2, 0)),
        'si_sib7_p6': si(sib7(6)),
        'si_sib7_none': si(sib7(None)),
        'si_sib6_p6': si(sib6([2, 6], [1])),
        'si_sib6_p4': si(sib6([4])),
        'si_sib6_tdd7_sib7_p1': si(sib6([], [7]), sib7(1)),
        'si_sib5': si(('sib5', rv(D.SystemInformationBlockType5, 'x'))),
        'rc_intra_eea0_eia2': reconf(('intraLTE', {'securityAlgorithmConfig': {'cipheringAlgorithm': 'eea0', 'integrityProtAlgorithm': 'eia2'}, 'keyChangeIndicator': False, 'nextHopChainingCount': 3})),
        'rc_intra_eea2_eia2': reconf(('intraLTE', {'securityAlgorithmConfig': {'cipheringAlgorithm': 'eea2', 'integrityProtAlgorithm': 'eia2'}, 'keyChangeIndicator': True, 'nextHopChainingCount': 0})),
        'rc_intra_eea1_eia0': reconf(('intraLTE', {'securityAlgorithmConfig': {'cipheringAlgorithm': 'eea1', 'integrityProtAlgorithm': 'eia0-v920'}, 'keyChangeIndicator': False, 'nextHopChainingCount': 7}), extra=False),
        'rc_intra_noalg': reconf(('intraLTE', {'keyChangeIndicator': False, 'nextHopChainingCount': 1})),
        'rc_inter_eea0_eia1': reconf(('interRAT', {'securityAlgorithmConfig': {'cipheringAlgorithm': 'eea0', 'integrityProtAlgorithm': 'eia1'}, 'nas-SecurityParamToEUTRA': b'\x01\x02\x03\x04\x05\x06'})),
        'rc_nosec': reconf(None),
        'mob_r8_ho_geran': mob('mobilityFromEUTRACommand-r8', False, ho('geran')),
        'mob_r8_ho_geran_csfb': mob('mobilityFromEUTRACommand-r8', True, ho('geran')),
        'mob_r8_ho_utra': mob('mobilityFromEUTRACommand-r8', False, ho('utra')),
        'mob_r9_ho_geran': mob('mobilityFromEUTRACommand-r9', False, ho('geran')),
        'mob_r8_cco': mob('mobilityFromEUTRACommand-r8', False, cco),
        # New messages go at the end: the random parts of those above then stay as they were
        'si_sib5_p7': si(sib5(None, 3, 7)),
        'si_sib5_p2': si(sib5(2, None)),
        'si_sib5_none': si(sib5(None)),
        'rc_scg_eea0': reconf_ext(v1250=scg('eea0')),
        'rc_scg_eea2': reconf_ext(v1250=scg('eea2')),
        'rc_scg_noalg': reconf_ext(v1250=scg(None)),
        'rc_v1530_intra_eea0': reconf_ext(v1530=ho15('intra5GC', 'eea0', 'eia2')),
        'rc_v1530_toepc_eea0': reconf_ext(v1530=ho15('fivegc-ToEPC', 'eea0', 'eia1')),
        'rc_v1530_to5gc_eea0': reconf_ext(v1530=ho15('epc-To5GC', 'eea0', 'eia2')),
        'rc_v1530_intra_eea2': reconf_ext(v1530=ho15('intra5GC', 'eea2', 'eia2')),
        'rc_ho_eea2_scg_eea0': reconf_ext(v1250=scg('eea0'), sec=('intraLTE', {'securityAlgorithmConfig': {'cipheringAlgorithm': 'eea2', 'integrityProtAlgorithm': 'eia2'}, 'keyChangeIndicator': False, 'nextHopChainingCount': 1})),
        'sib1_home': sib1_plmns(0x1111111, ('001', '01')),
        'sib1_shared': sib1_plmns(0x2222222, ('901', '70'), (None, '01'), ('001', '01')),
        'sib1_home_id_other_plmn': sib1_plmns(0x1111111, ('901', '70')),
        'sib1_no_mcc': sib1_plmns(0x3333333, (None, '01')),
    }


def main():
    schema = Schema()
    roots = {name: schema.build(obj, name) for name, obj in ROOTS.items()}
    os.makedirs(os.path.dirname(SCHEMA_OUT), exist_ok=True)
    with open(SCHEMA_OUT, "w") as f:
        json.dump({"source": "3GPP TS 36.331 ASN.1 as compiled in pycrate (pycrate_asn1dir.RRCLTE)",
                   "roots": roots, "types": schema.types}, f, separators=(",", ":"))
        f.write("\n")
    cases = make_cases(random.Random(36331))
    named = named_cases(random.Random(7))
    os.makedirs(os.path.dirname(VECTORS_OUT), exist_ok=True)
    with open(VECTORS_OUT, "w") as f:
        json.dump({"cases": cases, "named": named}, f, separators=(",", ":"))
        f.write("\n")
    print("schema: %d types, %d bytes" % (len(schema.types), os.path.getsize(SCHEMA_OUT)))
    print("vectors: %d cases, %d bytes" % (len(cases), os.path.getsize(VECTORS_OUT)))


if __name__ == "__main__":
    sys.setrecursionlimit(10000)
    main()
