import CoreAudio
import Foundation

/// When an app records from Bluetooth headphones, they switch to call quality.
/// Keeping the Mac's own microphone selected avoids that.
enum MacMic {
    static func keep() {
        let system = AudioObjectID(kAudioObjectSystemObject)
        guard let now = OutputDevice.read(system, kAudioHardwarePropertyDefaultInputDevice, AudioObjectID(0)), now != 0,
              OutputDevice.isBluetooth(now), var mac = OutputDevice.list(kAudioHardwarePropertyDevices).first(where: isBuiltIn) else { return }
        var address = AudioObjectPropertyAddress(mSelector: kAudioHardwarePropertyDefaultInputDevice, mScope: kAudioObjectPropertyScopeGlobal, mElement: kAudioObjectPropertyElementMain)
        _ = AudioObjectSetPropertyData(system, &address, 0, nil, UInt32(MemoryLayout<AudioObjectID>.size), &mac)
    }

    private static func isBuiltIn(_ id: AudioObjectID) -> Bool {
        var streams = AudioObjectPropertyAddress(mSelector: kAudioDevicePropertyStreams, mScope: kAudioObjectPropertyScopeInput, mElement: kAudioObjectPropertyElementMain), bytes: UInt32 = 0
        return OutputDevice.read(id, kAudioDevicePropertyTransportType, UInt32(0)) == kAudioDeviceTransportTypeBuiltIn
            && AudioObjectGetPropertyDataSize(id, &streams, 0, nil, &bytes) == noErr && bytes > 0
    }
}
