// Plays straight to a USB speaker: finds its audio interface, takes it from the system driver and streams to it.
// For head units whose own USB audio is accepted by Android but never reaches the speaker.
#pragma once
#include <cstdint>
#include <string>

namespace fa5 {

/** The two system calls the driver needs, swappable so it can be tested against a pretend speaker. */
struct UsbSys {
    int (*ctl)(int fd, unsigned long req, void* arg);   // 0 or more, else -errno
    int (*wait)(int fd, int ms);                        // 1 something finished, 0 timed out, else -errno
};

class UsbOut {
public:
    /** [fd] from UsbDeviceConnection, [desc] its raw descriptors. Null with [err] filled in when it can't be used.
     *  [full] turns the speaker's USB volume all the way up instead of stopping a little short. */
    static UsbOut* open(int fd, const uint8_t* desc, int len, std::string& err, const UsbSys* sys = nullptr, bool full = false);
    ~UsbOut();
    /** Stereo floats at 48 kHz. Blocks until there is room, like an audio track. 0, or -errno when the speaker is gone. */
    int write(const float* stereo, int frames);
    std::string info() const;
private:
    UsbOut() = default;
    struct Impl;
    Impl* d = nullptr;
};

}  // namespace fa5
