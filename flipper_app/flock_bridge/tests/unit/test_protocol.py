"""
Unit tests for Flock Protocol encoding/decoding.

These tests verify the Python protocol implementation matches the C implementation,
without requiring a connected Flipper Zero.
"""

import pytest
import struct
from hypothesis import given, strategies as st, settings

import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).parent.parent))

from flock_protocol import (
    FlockProtocol, FlockMessageHeader, FlockMessageBuffer, FlockMessageType,
    FlockErrorCode, FlockStatusResponse, FlockWifiNetwork, FlockSubGhzDetection,
    FlockBleDevice, FlockIrDetection, FlockNfcDetection, FlockWipsAlert,
    FlockLfProbePayload, FlockIrStrobePayload, FlockWifiProbePayload,
    FlockSubGhzReplayPayload, FlockLfProbeV2Payload, FlockRfOutputEvent,
    FlockTpmsListenWindow, WifiSecurityType, SubGhzModulation,
    WipsAlertType, WipsSeverity,
    FlockSubGhzActivity, FlockNrf24Device, FlockLoopMeasurement, FlockPassiveStatus,
    SubGhzProbeType, PassiveStatusCode,
    FLOCK_PROTOCOL_VERSION, FLOCK_HEADER_SIZE, FLOCK_MAX_PAYLOAD_SIZE,
    FLOCK_MAX_MESSAGE_SIZE, FlockProbeResult, FlockProbeObservationType
)


class TestFlockMessageHeader:
    """Tests for message header encoding/decoding."""

    def test_header_pack_basic(self):
        """Test basic header packing."""
        header = FlockMessageHeader(
            version=FLOCK_PROTOCOL_VERSION,
            msg_type=FlockMessageType.HEARTBEAT,
            payload_length=0
        )
        packed = header.pack()
        assert len(packed) == FLOCK_HEADER_SIZE
        assert packed == bytes([0x01, 0x00, 0x00, 0x00])

    def test_header_pack_with_payload(self):
        """Test header packing with payload length."""
        header = FlockMessageHeader(
            version=FLOCK_PROTOCOL_VERSION,
            msg_type=FlockMessageType.STATUS_RESPONSE,
            payload_length=256
        )
        packed = header.pack()
        # Little-endian: 256 = 0x0100
        assert packed == bytes([0x01, 0x06, 0x00, 0x01])

    def test_header_unpack(self):
        """Test header unpacking."""
        data = bytes([0x01, 0x05, 0x10, 0x00])  # STATUS_REQUEST, length=16
        header = FlockMessageHeader.unpack(data)
        assert header.version == FLOCK_PROTOCOL_VERSION
        assert header.msg_type == FlockMessageType.STATUS_REQUEST
        assert header.payload_length == 16

    def test_header_unpack_large_payload(self):
        """Test header unpacking with large payload length."""
        data = bytes([0x01, 0x02, 0x00, 0x08])  # WIFI_SCAN_RESULT, length=2048
        header = FlockMessageHeader.unpack(data)
        assert header.payload_length == 2048

    def test_header_unpack_too_short(self):
        """Test header unpacking fails with too little data."""
        with pytest.raises(ValueError, match="Header too short"):
            FlockMessageHeader.unpack(bytes([0x01, 0x00]))

    def test_header_validate_correct_version(self):
        """Test header validation with correct version."""
        header = FlockMessageHeader(version=FLOCK_PROTOCOL_VERSION)
        assert header.validate() is True

    def test_header_validate_wrong_version(self):
        """Test header validation with wrong version."""
        header = FlockMessageHeader(version=99)
        assert header.validate() is False

    def test_header_roundtrip(self):
        """Test header pack/unpack roundtrip."""
        original = FlockMessageHeader(
            version=FLOCK_PROTOCOL_VERSION,
            msg_type=FlockMessageType.SUBGHZ_SCAN_RESULT,
            payload_length=1234
        )
        packed = original.pack()
        unpacked = FlockMessageHeader.unpack(packed)
        assert unpacked.version == original.version
        assert unpacked.msg_type == original.msg_type
        assert unpacked.payload_length == original.payload_length

    @given(st.integers(min_value=0, max_value=255),
           st.integers(min_value=0, max_value=65535))
    @settings(max_examples=100)
    def test_header_roundtrip_property(self, msg_type, payload_length):
        """Property-based test for header roundtrip."""
        original = FlockMessageHeader(
            version=FLOCK_PROTOCOL_VERSION,
            msg_type=msg_type,
            payload_length=payload_length
        )
        unpacked = FlockMessageHeader.unpack(original.pack())
        assert unpacked.msg_type == original.msg_type
        assert unpacked.payload_length == original.payload_length


class TestFlockProtocolMessages:
    """Tests for complete message creation and parsing."""

    def test_create_heartbeat(self):
        """Test heartbeat message creation."""
        msg = FlockProtocol.create_heartbeat()
        assert len(msg) == FLOCK_HEADER_SIZE
        header = FlockMessageHeader.unpack(msg)
        assert header.msg_type == FlockMessageType.HEARTBEAT
        assert header.payload_length == 0

    def test_create_status_request(self):
        """Test status request message creation."""
        msg = FlockProtocol.create_status_request()
        header = FlockMessageHeader.unpack(msg)
        assert header.msg_type == FlockMessageType.STATUS_REQUEST
        assert header.payload_length == 0

    def test_create_wifi_scan_request(self):
        """Test WiFi scan request message creation."""
        msg = FlockProtocol.create_wifi_scan_request()
        header = FlockMessageHeader.unpack(msg)
        assert header.msg_type == FlockMessageType.WIFI_SCAN_REQUEST

    def test_create_subghz_scan_request(self):
        """Test Sub-GHz scan request message creation."""
        msg = FlockProtocol.create_subghz_scan_request(300000000, 928000000)
        header, payload = FlockProtocol.parse_message(msg)
        assert header.msg_type == FlockMessageType.SUBGHZ_SCAN_REQUEST
        assert header.payload_length == 8
        freq_start, freq_end = struct.unpack('<II', payload)
        assert freq_start == 300000000
        assert freq_end == 928000000

    def test_create_error(self):
        """Test error message creation."""
        msg = FlockProtocol.create_error(FlockErrorCode.NOT_IMPLEMENTED, "Test error")
        header, payload = FlockProtocol.parse_message(msg)
        assert header.msg_type == FlockMessageType.ERROR
        error_code, error_msg = FlockProtocol.parse_error(payload)
        assert error_code == FlockErrorCode.NOT_IMPLEMENTED
        assert error_msg == "Test error"

    def test_create_error_truncates_long_message(self):
        """Test error message truncates messages over 64 chars."""
        long_msg = "x" * 100
        msg = FlockProtocol.create_error(FlockErrorCode.INVALID_MSG, long_msg)
        header, payload = FlockProtocol.parse_message(msg)
        error_code, error_msg = FlockProtocol.parse_error(payload)
        assert len(error_msg) == 64

    def test_create_lf_probe(self):
        """Test LF probe message creation."""
        msg = FlockProtocol.create_lf_probe(2000)
        header, payload = FlockProtocol.parse_message(msg)
        assert header.msg_type == FlockMessageType.LF_PROBE_TX
        probe = FlockLfProbePayload.unpack(payload)
        assert probe.duration_ms == 2000

    def test_create_ir_strobe(self):
        """Test IR strobe message creation."""
        msg = FlockProtocol.create_ir_strobe(14, 50, 1000)
        header, payload = FlockProtocol.parse_message(msg)
        assert header.msg_type == FlockMessageType.IR_STROBE_TX
        strobe = FlockIrStrobePayload.unpack(payload)
        assert strobe.frequency_hz == 14
        assert strobe.duty_cycle == 50
        assert strobe.duration_ms == 1000

    def test_create_wifi_probe(self):
        """Test WiFi probe message creation."""
        msg = FlockProtocol.create_wifi_probe("TestSSID")
        header, payload = FlockProtocol.parse_message(msg)
        assert header.msg_type == FlockMessageType.WIFI_PROBE_TX
        probe = FlockWifiProbePayload.unpack(payload)
        assert probe.ssid == "TestSSID"

    def test_create_subghz_replay(self):
        """Test Sub-GHz replay message creation."""
        signal_data = bytes([0x01, 0x02, 0x03, 0x04])
        msg = FlockProtocol.create_subghz_replay(433920000, signal_data, 5)
        header, payload = FlockProtocol.parse_message(msg)
        assert header.msg_type == FlockMessageType.SUBGHZ_REPLAY_TX
        replay = FlockSubGhzReplayPayload.unpack(payload)
        assert replay.frequency == 433920000
        assert replay.data == signal_data
        assert replay.repeat_count == 5

    def test_parse_message_too_short(self):
        """Test parse_message fails with too short data."""
        with pytest.raises(ValueError, match="Message too short"):
            FlockProtocol.parse_message(bytes([0x01, 0x00]))

    def test_parse_message_incomplete(self):
        """Test parse_message fails with incomplete message."""
        # Header says 100 bytes payload, but only 10 provided
        header = bytes([0x01, 0x00, 0x64, 0x00])  # length=100
        with pytest.raises(ValueError, match="Message incomplete"):
            FlockProtocol.parse_message(header + bytes(10))

    def test_parse_message_invalid_version(self):
        """Test parse_message fails with invalid version."""
        msg = bytes([0x99, 0x00, 0x00, 0x00])  # Invalid version
        with pytest.raises(ValueError, match="Invalid protocol version"):
            FlockProtocol.parse_message(msg)

    def test_create_message_oversized_payload(self):
        """Test create_message rejects oversized payloads."""
        oversized = bytes(FLOCK_MAX_PAYLOAD_SIZE + 1)
        with pytest.raises(ValueError, match="Payload too large"):
            FlockProtocol.create_message(FlockMessageType.HEARTBEAT, oversized)


class TestFlockStatusResponse:
    """Tests for status response encoding/decoding."""

    def test_status_response_pack(self):
        """Test status response packing."""
        status = FlockStatusResponse(
            protocol_version=1,
            wifi_board_connected=True,
            subghz_ready=True,
            ble_ready=True,
            ir_ready=True,
            nfc_ready=True,
            battery_percent=85,
            uptime_seconds=3600,
            wifi_scan_count=10,
            subghz_detection_count=25,
            ble_scan_count=5,
            ir_detection_count=3,
            nfc_detection_count=2,
            wips_alert_count=1
        )
        packed = status.pack()
        assert len(packed) == FlockStatusResponse.SIZE

    def test_status_response_unpack(self):
        """Test status response unpacking."""
        status = FlockStatusResponse(
            protocol_version=1,
            wifi_board_connected=True,
            subghz_ready=True,
            ble_ready=False,
            ir_ready=True,
            nfc_ready=True,
            battery_percent=75,
            uptime_seconds=7200,
            wifi_scan_count=20,
            subghz_detection_count=50,
            ble_scan_count=0,
            ir_detection_count=15,
            nfc_detection_count=8,
            wips_alert_count=3
        )
        packed = status.pack()
        unpacked = FlockStatusResponse.unpack(packed)

        assert unpacked.protocol_version == 1
        assert unpacked.wifi_board_connected is True
        assert unpacked.subghz_ready is True
        assert unpacked.ble_ready is False
        assert unpacked.ir_ready is True
        assert unpacked.nfc_ready is True
        assert unpacked.battery_percent == 75
        assert unpacked.uptime_seconds == 7200
        assert unpacked.wifi_scan_count == 20
        assert unpacked.subghz_detection_count == 50
        assert unpacked.ble_scan_count == 0
        assert unpacked.ir_detection_count == 15
        assert unpacked.nfc_detection_count == 8
        assert unpacked.wips_alert_count == 3


class TestFlockWifiNetwork:
    """Tests for WiFi network structure encoding/decoding."""

    def test_wifi_network_pack(self):
        """Test WiFi network packing."""
        network = FlockWifiNetwork(
            ssid="TestNetwork",
            bssid=bytes([0xAA, 0xBB, 0xCC, 0xDD, 0xEE, 0xFF]),
            rssi=-65,
            channel=6,
            security=WifiSecurityType.WPA2,
            hidden=False
        )
        packed = network.pack()
        assert len(packed) == FlockWifiNetwork.SIZE

    def test_wifi_network_roundtrip(self):
        """Test WiFi network pack/unpack roundtrip."""
        original = FlockWifiNetwork(
            ssid="MyHomeNetwork",
            bssid=bytes([0x11, 0x22, 0x33, 0x44, 0x55, 0x66]),
            rssi=-72,
            channel=11,
            security=WifiSecurityType.WPA3,
            hidden=True
        )
        packed = original.pack()
        unpacked = FlockWifiNetwork.unpack(packed)

        assert unpacked.ssid == original.ssid
        assert unpacked.bssid == original.bssid
        assert unpacked.rssi == original.rssi
        assert unpacked.channel == original.channel
        assert unpacked.security == original.security
        assert unpacked.hidden == original.hidden

    def test_wifi_network_ssid_truncation(self):
        """Test WiFi network SSID truncation for long names."""
        long_ssid = "A" * 50  # Longer than 32 chars
        network = FlockWifiNetwork(ssid=long_ssid)
        packed = network.pack()
        unpacked = FlockWifiNetwork.unpack(packed)
        assert len(unpacked.ssid) <= 32


class TestFlockSubGhzDetection:
    """Tests for Sub-GHz detection structure encoding/decoding."""

    def test_subghz_detection_pack(self):
        """Test Sub-GHz detection packing."""
        detection = FlockSubGhzDetection(
            frequency=433920000,
            rssi=-45,
            modulation=SubGhzModulation.OOK,
            duration_ms=150,
            bandwidth=500000,
            protocol_id=1,
            protocol_name="Princeton"
        )
        packed = detection.pack()
        assert len(packed) == FlockSubGhzDetection.SIZE

    def test_subghz_detection_roundtrip(self):
        """Test Sub-GHz detection pack/unpack roundtrip."""
        original = FlockSubGhzDetection(
            frequency=315000000,
            rssi=-60,
            modulation=SubGhzModulation.FSK,
            duration_ms=200,
            bandwidth=250000,
            protocol_id=5,
            protocol_name="Came"
        )
        packed = original.pack()
        unpacked = FlockSubGhzDetection.unpack(packed)

        assert unpacked.frequency == original.frequency
        assert unpacked.rssi == original.rssi
        assert unpacked.modulation == original.modulation
        assert unpacked.duration_ms == original.duration_ms
        assert unpacked.bandwidth == original.bandwidth
        assert unpacked.protocol_id == original.protocol_id
        assert unpacked.protocol_name == original.protocol_name


class TestFlockSubGhzDecoded:
    """Tests for the decoded Sub-GHz frame message (0x41)."""

    def test_parse_subghz_decoded(self):
        text = "Schrader GG4\r\nId:0x1A2B3C4D\r\n"
        payload = struct.pack('<IIbBB', 120, 433920000, -71, 0, len(text))
        payload += b"Schrader GG4".ljust(16, b'\x00') + text.encode()
        ts, freq, rssi, proto_id, name, decoded = FlockProtocol.parse_subghz_decoded(payload)
        assert (ts, freq, rssi, proto_id) == (120, 433920000, -71, 0)
        assert name == "Schrader GG4"
        assert decoded == text

    def test_parse_subghz_decoded_too_short(self):
        with pytest.raises(ValueError):
            FlockProtocol.parse_subghz_decoded(b'\x00' * 26)


class TestPassiveMessages:
    """Passive listener configs (0x20-0x22, 0x26, 0x27) and results (0x45-0x48). Byte layouts
    are the ones in protocol/flock_protocol.h (little-endian)."""

    def test_subghz_config_layout(self):
        msg = FlockProtocol.create_subghz_config(SubGhzProbeType.LORAWAN, 868100000, 1)
        assert msg == bytes([1, 0x20, 6, 0, 8]) + struct.pack('<I', 868100000) + bytes([1])

    def test_subghz_config_stop(self):
        msg = FlockProtocol.create_subghz_config(SubGhzProbeType.STOP)
        assert msg[4] == 0xFF and len(msg) == 10

    def test_ir_and_nrf24_config(self):
        assert FlockProtocol.create_ir_config(True) == bytes([1, 0x21, 1, 0, 1])
        assert FlockProtocol.create_ir_config(False) == bytes([1, 0x21, 1, 0, 0])
        assert FlockProtocol.create_nrf24_config(True) == bytes([1, 0x22, 1, 0, 1])

    def test_gpio_loop_measure(self):
        assert FlockProtocol.create_gpio_loop_measure(True, 500) == bytes([1, 0x26, 3, 0, 1, 0xF4, 0x01])
        # window limited to 100-2000
        assert FlockProtocol.create_gpio_loop_measure(True, 5)[5:] == struct.pack('<H', 100)
        assert FlockProtocol.create_gpio_loop_measure(False, 9999)[4:] == bytes([0]) + struct.pack('<H', 2000)

    def test_nfcv_config(self):
        assert FlockProtocol.create_nfcv_config(True) == bytes([1, 0x27, 1, 0, 1])

    def test_subghz_activity_roundtrip(self):
        a = FlockSubGhzActivity(probe_type=1, frequency=851012500, rssi_avg=-72, rssi_peak=-41,
                                duty_pct=97, burst_count=3, burst_mean_ms=480,
                                burst_period_ms=0, window_ms=1500)
        packed = a.pack()
        assert len(packed) == 16
        assert packed[0] == 1 and packed[1:5] == struct.pack('<I', 851012500)
        assert FlockProtocol.parse_subghz_activity(packed) == a

    def test_nrf24_device_roundtrip(self):
        d = FlockNrf24Device(address=bytes([1, 2, 3, 4, 5]), address_len=5, channel=74,
                             packet_count=300, device_type=1, flags=1)
        packed = d.pack()
        assert len(packed) == 11
        assert packed[7:9] == struct.pack('<H', 300)
        assert FlockProtocol.parse_nrf24_device(packed) == d

    def test_loop_measurement_roundtrip(self):
        m = FlockLoopMeasurement(frequency_hz=87500, edge_count=43750, window_ms=500, stable=1)
        packed = m.pack()
        assert len(packed) == 11
        assert FlockProtocol.parse_loop_measurement(packed) == m

    def test_passive_status_roundtrip(self):
        st_ = FlockPassiveStatus(config_msg_type=0x20, probe_type=SubGhzProbeType.LOJACK,
                                 status=PassiveStatusCode.FREQ_UNSUPPORTED)
        assert st_.pack() == bytes([0x20, 2, 2])
        assert FlockProtocol.parse_passive_status(st_.pack()) == st_

    def test_truncated_payloads_are_rejected(self):
        with pytest.raises(ValueError):
            FlockProtocol.parse_subghz_activity(b'\x00' * 15)
        with pytest.raises(ValueError):
            FlockProtocol.parse_nrf24_device(b'\x00' * 10)
        with pytest.raises(ValueError):
            FlockProtocol.parse_loop_measurement(b'\x00' * 10)
        with pytest.raises(ValueError):
            FlockProtocol.parse_passive_status(b'\x00' * 2)


class TestFlockNfcDetection:
    """Tests for NFC detection structure encoding/decoding."""

    def test_nfc_detection_pack(self):
        """Test NFC detection packing."""
        detection = FlockNfcDetection(
            uid=bytes([0x04, 0x12, 0x34, 0x56, 0x78, 0x9A, 0xBC, 0x00, 0x00, 0x00]),
            uid_len=7,
            nfc_type=1,  # Type A
            sak=0x08,
            atqa=bytes([0x04, 0x00]),
            type_name="MIFARE Classic"
        )
        packed = detection.pack()
        assert len(packed) == FlockNfcDetection.SIZE

    def test_nfc_detection_roundtrip(self):
        """Test NFC detection pack/unpack roundtrip."""
        original = FlockNfcDetection(
            uid=bytes([0x04, 0x11, 0x22, 0x33, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00]),
            uid_len=4,
            nfc_type=1,
            sak=0x00,
            atqa=bytes([0x44, 0x00]),
            type_name="Ultralight"
        )
        packed = original.pack()
        unpacked = FlockNfcDetection.unpack(packed)

        assert unpacked.uid[:original.uid_len] == original.uid[:original.uid_len]
        assert unpacked.uid_len == original.uid_len
        assert unpacked.nfc_type == original.nfc_type
        assert unpacked.sak == original.sak
        assert unpacked.atqa == original.atqa
        assert unpacked.type_name == original.type_name


class TestFlockMessageBuffer:
    """Tests for message buffer stream processing."""

    def test_buffer_single_message(self):
        """Test buffer with single complete message."""
        buffer = FlockMessageBuffer()
        msg = FlockProtocol.create_heartbeat()
        buffer.append(msg)
        messages = buffer.get_messages()
        assert len(messages) == 1
        assert messages[0][0].msg_type == FlockMessageType.HEARTBEAT

    def test_buffer_multiple_messages(self):
        """Test buffer with multiple complete messages."""
        buffer = FlockMessageBuffer()
        buffer.append(FlockProtocol.create_heartbeat())
        buffer.append(FlockProtocol.create_status_request())
        buffer.append(FlockProtocol.create_heartbeat())
        messages = buffer.get_messages()
        assert len(messages) == 3

    def test_buffer_partial_message(self):
        """Test buffer with partial message waits for more data."""
        buffer = FlockMessageBuffer()
        msg = FlockProtocol.create_subghz_scan_request()
        # Only send first half
        buffer.append(msg[:len(msg)//2])
        messages = buffer.get_messages()
        assert len(messages) == 0
        # Send rest
        buffer.append(msg[len(msg)//2:])
        messages = buffer.get_messages()
        assert len(messages) == 1

    def test_buffer_fragmented_receive(self):
        """Test buffer handles fragmented byte-by-byte receive."""
        buffer = FlockMessageBuffer()
        msg = FlockProtocol.create_heartbeat()
        for byte in msg:
            buffer.append(bytes([byte]))
        messages = buffer.get_messages()
        assert len(messages) == 1

    def test_buffer_invalid_version_recovery(self):
        """Test buffer recovers from invalid version byte."""
        buffer = FlockMessageBuffer()
        # Invalid data followed by valid message
        buffer.append(bytes([0x99, 0x99, 0x99]))
        buffer.append(FlockProtocol.create_heartbeat())
        messages = buffer.get_messages()
        assert len(messages) == 1
        assert messages[0][0].msg_type == FlockMessageType.HEARTBEAT

    def test_buffer_oversized_payload_recovery(self):
        """Test buffer recovers from oversized payload length."""
        buffer = FlockMessageBuffer()
        # Invalid header with oversized payload
        buffer.append(bytes([0x01, 0x00, 0xFF, 0xFF]))  # payload_length=65535
        buffer.append(FlockProtocol.create_heartbeat())
        messages = buffer.get_messages()
        # Should recover and find the valid heartbeat
        assert len(messages) >= 1

    def test_buffer_clear(self):
        """Test buffer clear."""
        buffer = FlockMessageBuffer()
        buffer.append(FlockProtocol.create_heartbeat())
        buffer.clear()
        messages = buffer.get_messages()
        assert len(messages) == 0

    def test_buffer_overflow_protection(self):
        """Test buffer doesn't grow unbounded."""
        buffer = FlockMessageBuffer(max_size=1000)
        # Add more data than max_size
        for _ in range(20):
            buffer.append(bytes(100))
        # Buffer should be truncated
        assert len(buffer.buffer) <= 1000


class TestFlockWipsAlert:
    """Tests for WIPS alert structure encoding/decoding."""

    def test_wips_alert_pack(self):
        """Test WIPS alert packing."""
        alert = FlockWipsAlert(
            timestamp=1234567890,
            alert_type=WipsAlertType.DEAUTH_ATTACK,
            severity=WipsSeverity.HIGH,
            ssid="TargetNetwork",
            bssid_count=2,
            bssids=[
                bytes([0xAA, 0xBB, 0xCC, 0xDD, 0xEE, 0xFF]),
                bytes([0x11, 0x22, 0x33, 0x44, 0x55, 0x66])
            ],
            description="Deauthentication attack detected"
        )
        packed = alert.pack()
        assert len(packed) == FlockWipsAlert.SIZE

    def test_wips_alert_roundtrip(self):
        """Test WIPS alert pack/unpack roundtrip."""
        original = FlockWipsAlert(
            timestamp=9999999,
            alert_type=WipsAlertType.EVIL_TWIN,
            severity=WipsSeverity.CRITICAL,
            ssid="FakeNetwork",
            bssid_count=1,
            bssids=[bytes([0xDE, 0xAD, 0xBE, 0xEF, 0x00, 0x01])],
            description="Evil twin AP detected"
        )
        packed = original.pack()
        unpacked = FlockWipsAlert.unpack(packed)

        assert unpacked.timestamp == original.timestamp
        assert unpacked.alert_type == original.alert_type
        assert unpacked.severity == original.severity
        assert unpacked.ssid == original.ssid
        # Description may be truncated
        assert original.description in unpacked.description or unpacked.description in original.description


class TestParseResults:
    """Tests for result parsing functions."""

    def test_parse_wifi_result(self):
        """Test WiFi result parsing."""
        # Create a mock WiFi result payload
        timestamp = 12345
        networks = [
            FlockWifiNetwork(ssid="Net1", rssi=-50, channel=1),
            FlockWifiNetwork(ssid="Net2", rssi=-70, channel=6),
        ]
        payload = struct.pack('<IB', timestamp, len(networks))
        for net in networks:
            payload += net.pack()

        ts, parsed_networks = FlockProtocol.parse_wifi_result(payload)
        assert ts == timestamp
        assert len(parsed_networks) == 2
        assert parsed_networks[0].ssid == "Net1"
        assert parsed_networks[1].ssid == "Net2"

    def test_parse_subghz_result(self):
        """Test Sub-GHz result parsing."""
        timestamp = 54321
        freq_start = 300000000
        freq_end = 500000000
        detections = [
            FlockSubGhzDetection(frequency=433920000, rssi=-40, protocol_name="Test")
        ]
        payload = struct.pack('<IIIB', timestamp, freq_start, freq_end, len(detections))
        for det in detections:
            payload += det.pack()

        ts, fs, fe, parsed = FlockProtocol.parse_subghz_result(payload)
        assert ts == timestamp
        assert fs == freq_start
        assert fe == freq_end
        assert len(parsed) == 1
        assert parsed[0].frequency == 433920000

    def test_subghz_signal_type_tail(self):
        """The signal-type tail follows the records and leaves the record layout alone."""
        det = FlockSubGhzDetection(frequency=433920000, rssi=-35, protocol_name="JAMMING")
        base = struct.pack('<IIIB', 1, 433920000, 433920000, 1) + det.pack()
        # Firmware before the tail: no types
        assert FlockProtocol.parse_subghz_signal_types(base) == []
        # With the tail (5 = SubGhzSignalJamming); the records parse exactly as before
        tailed = base + bytes([5])
        assert FlockProtocol.parse_subghz_signal_types(tailed) == [5]
        _, _, _, parsed = FlockProtocol.parse_subghz_result(tailed)
        assert len(parsed) == 1
        assert parsed[0].protocol_name == "JAMMING"
        # A reader that predates the tail counts whole records from the payload length
        assert (len(tailed) - 13) // FlockSubGhzDetection.SIZE == 1

    def test_parse_nfc_result(self):
        """Test NFC result parsing."""
        timestamp = 99999
        detections = [
            FlockNfcDetection(uid_len=4, sak=0x08, type_name="Classic")
        ]
        payload = struct.pack('<IB', timestamp, len(detections))
        for det in detections:
            payload += det.pack()

        ts, parsed = FlockProtocol.parse_nfc_result(payload)
        assert ts == timestamp
        assert len(parsed) == 1
        assert parsed[0].sak == 0x08


class TestProbeEnvelope:
    def test_golden_lf_request(self):
        frames = FlockProtocol.create_probe_request_frames(0x78563412, 0x0E, struct.pack('<H', 2500))
        assert frames == [bytes.fromhex('01 23 0c 00 12 34 56 78 01 0e 02 00 01 00 c4 09')]
        op_id, schema, inner, total, count, fragment = FlockProtocol.parse_probe_request(frames[0][4:])
        assert (op_id, schema, inner, total, count, fragment) == (0x78563412, 1, 0x0E, 2, 1, b'\xc4\x09')

    def test_schema2_lf_golden_and_old_schema_interoperability(self):
        payload = FlockLfProbeV2Payload(2500, 500, 1000, 0b11, 0)
        frame = FlockProtocol.create_lf_probe_schema2(payload)[0]
        assert frame == bytes.fromhex(
            '01 23 12 00 12 34 56 78 02 0e 08 00 01 00 c4 09 f4 01 e8 03 03 00')
        parsed = FlockProtocol.parse_probe_request(frame[4:])
        assert parsed[:5] == (0x78563412, 2, 0x0E, 8, 1)
        assert FlockLfProbeV2Payload.unpack(parsed[5]) == payload
        # A PR1 app still sends the schema-1 two-byte golden request unchanged.
        legacy = FlockProtocol.create_probe_request_frames(
            0x78563412, 0x0E, struct.pack('<H', 2500), schema=1)
        assert legacy[0] == bytes.fromhex(
            '01 23 0c 00 12 34 56 78 01 0e 02 00 01 00 c4 09')
        assert FlockProtocol.parse_probe_request(legacy[0][4:])[1] == 1

    @pytest.mark.parametrize('payload', [
        FlockLfProbeV2Payload(99), FlockLfProbeV2Payload(5001),
        FlockLfProbeV2Payload(1000, 1001, 0),
        FlockLfProbeV2Payload(1000, 0, 2001),
        FlockLfProbeV2Payload(1000, 0, 0, 4),
        FlockLfProbeV2Payload(1000, 0, 0, 3, 1),
        FlockLfProbeV2Payload(2001, 1000, 2000, 3),
    ])
    def test_schema2_lf_negative_ranges_and_budget(self, payload):
        with pytest.raises(ValueError):
            payload.validate()
        with pytest.raises(ValueError):
            FlockProtocol.create_lf_probe_schema2(payload)

    def test_schema2_lf_exact_length_zero_mask_and_8000_boundary(self):
        assert FlockLfProbeV2Payload.unpack(FlockLfProbeV2Payload(2000, 1000, 2000, 3).pack())
        assert FlockLfProbeV2Payload.unpack(FlockLfProbeV2Payload(100, 0, 0, 0).pack())
        for body in (bytes(7), bytes(9)):
            with pytest.raises(ValueError):
                FlockLfProbeV2Payload.unpack(body)

    def test_rf_output_and_tpms_window_golden_bodies(self):
        output = FlockRfOutputEvent(1, 125000, 2500, 0)
        assert output.pack() == bytes.fromhex('01 48 e8 01 00 c4 09 00')
        assert FlockRfOutputEvent.unpack(output.pack()) == output
        window = FlockTpmsListenWindow(1, 1, 315000000, 500, 255, 0x000f)
        assert window.pack() == bytes.fromhex('01 01 c0 84 c6 12 f4 01 ff 0f 00')
        assert FlockTpmsListenWindow.unpack(window.pack()) == window
        for value, cls in ((output, FlockRfOutputEvent), (window, FlockTpmsListenWindow)):
            body = value.pack()
            for malformed in (body[:-1], body + b'x'):
                with pytest.raises(ValueError):
                    cls.unpack(malformed)
        with pytest.raises(ValueError):
            FlockRfOutputEvent(0).pack()
        with pytest.raises(ValueError):
            FlockTpmsListenWindow(1, 6, 315000000, 0, 0, 0).pack()

    def test_schema2_observation_wrapper_and_unknown_body_preservation(self):
        frame = FlockProtocol.create_probe_observation(
            0x78563412, 2, 0x0E, FlockProbeObservationType.RF_OUTPUT_EVENT,
            bytes.fromhex('01 48 e8 01 00 c4 09 00'), observed_uptime_ms=0x01020304)
        parsed = FlockProtocol.parse_probe_observation(frame[4:])
        assert parsed[:6] == (0x78563412, 2, 0x0E, 4, 1, 0x01020304)
        assert parsed[6] == bytes.fromhex('01 48 e8 01 00 c4 09 00')
        unknown = FlockProtocol.create_probe_observation(7, 2, 0x0E, 200, b'\x00raw\xff')
        assert FlockProtocol.parse_probe_observation(unknown[4:])[-1] == b'\x00raw\xff'
        with pytest.raises(ValueError):
            FlockProtocol.create_probe_observation(1, 2, 0x0E, 4, bytes(257))

    def test_bounded_chunks_and_empty_params(self):
        frames = FlockProtocol.create_probe_request_frames(7, 0x14, bytes(range(256)) * 8)
        assert len(frames) == 5
        assert all(len(frame) <= 504 for frame in frames)
        assert FlockProtocol.create_probe_request_frames(1, 0x0E, b'')[0][4:] == \
            struct.pack('<IBBHH', 1, 1, 0x0E, 0, 1)
        with pytest.raises(ValueError):
            FlockProtocol.create_probe_request_frames(1, 0x0E, bytes(2049))
        with pytest.raises(ValueError):
            FlockProtocol.create_probe_request_frames(0, 0x0E, b'')
        with pytest.raises(ValueError):
            FlockProtocol.create_probe_cancel(0)

    def test_result_every_code_and_negative_lengths(self):
        for code in FlockProbeResult:
            body = struct.pack('<IBBBBIBB', 0x12345678, 1, 0x0E, code, 5, 0x01020304, 1, ord('x'))
            parsed = FlockProtocol.parse_probe_result(body)
            assert parsed == (0x12345678, 1, 0x0E, code, 5, 0x01020304, 'x')
            with pytest.raises(ValueError):
                FlockProtocol.parse_probe_result(body + b'trailing')
            with pytest.raises(ValueError):
                FlockProtocol.parse_probe_result(body[:-1])
        with pytest.raises(ValueError):
            FlockProtocol.parse_probe_result(bytes(13))

    def test_observation_exact_body_and_bounds(self):
        body = struct.pack('<IBBBBIH', 1, 1, 0x10, 1, 3, 123, 2) + b'ok'
        parsed = FlockProtocol.parse_probe_observation(body)
        assert parsed[-1] == b'ok'
        with pytest.raises(ValueError):
            FlockProtocol.parse_probe_observation(body[:-1])
        with pytest.raises(ValueError):
            FlockProtocol.parse_probe_observation(body + b'x')
        with pytest.raises(ValueError):
            FlockProtocol.parse_probe_observation(body[:13])

    def test_status_prefix_tail_and_future_suffix(self):
        old = FlockStatusResponse(battery_percent=85)
        assert len(old.pack()) == 23
        assert FlockStatusResponse.unpack(old.pack()).has_probe_status_tail is False
        current = FlockStatusResponse(
            probe_schema_version=2, implemented_probes=0x5ff,
            external_protocol_version=2, external_capabilities=0x1234,
            probes_armed=True, arm_remaining_ms=0x4567)
        packed = current.pack_with_probe_tail()
        assert len(packed) == 42
        unpacked = FlockStatusResponse.unpack(packed + b'future')
        assert unpacked.has_probe_status_tail is True
        assert unpacked.probe_schema_version == 2
        assert unpacked.implemented_probes == 0x5ff
        assert unpacked.external_capabilities == 0x1234
        assert unpacked.arm_remaining_ms == 0x4567
        for length in (22, 24, 41):
            with pytest.raises(ValueError):
                FlockStatusResponse.unpack(bytes(length))


if __name__ == '__main__':
    pytest.main([__file__, '-v'])
