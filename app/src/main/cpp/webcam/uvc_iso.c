/*
 * Panoptes 0.1.43.30 USB-Webcam: isochrones Lesen über usbdevfs (Linux-Kernel-Schnittstelle).
 *
 * Android-Java kann keine isochronen Übertragungen (UsbRequest nur Bulk/Interrupt), die meisten UVC-Webcams liefern
 * ihr Bild aber isochron. Dieser kleine Eigenbau reicht dafür: URBs anlegen, abschicken, fertige abholen, Teilpakete
 * zusammengeschoben nach Java geben, wieder abschicken. Das Datei-Handle kommt aus UsbDeviceConnection.getFileDescriptor()
 * (der App-Prozess hat nach der Rückfrage die Berechtigung); das Interface ist in Java bereits beansprucht und die
 * Alternativ-Einstellung gesetzt. Keine fremde Bibliothek (kein libusb/libuvc), nur Kernel-Header aus dem NDK.
 */
#include <jni.h>
#include <errno.h>
#include <poll.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <linux/usbdevice_fs.h>
#include <android/log.h>

#define TAG "PanoptesUvcIso"
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

typedef struct {
    int fd;
    int endpunkt;
    int pakete;      /* Teilpakete je URB */
    int paketBytes;  /* Puffer je Teilpaket */
    int anzahl;      /* URBs im Umlauf */
    int offen;       /* abgeschickt, noch nicht abgeholt */
    struct usbdevfs_urb **urbs;
} Iso;

static struct usbdevfs_urb *urb_neu(Iso *s, int nr) {
    size_t groesse = sizeof(struct usbdevfs_urb) + (size_t) s->pakete * sizeof(struct usbdevfs_iso_packet_desc);
    struct usbdevfs_urb *u = (struct usbdevfs_urb *) calloc(1, groesse);
    if (!u) return NULL;
    u->buffer = calloc((size_t) s->pakete, (size_t) s->paketBytes);
    if (!u->buffer) {
        free(u);
        return NULL;
    }
    u->type = USBDEVFS_URB_TYPE_ISO;
    u->endpoint = (unsigned char) s->endpunkt;
    u->flags = USBDEVFS_URB_ISO_ASAP;
    u->buffer_length = s->pakete * s->paketBytes;
    u->number_of_packets = s->pakete;
    u->usercontext = (void *) (intptr_t) nr;
    return u;
}

static int abschicken(Iso *s, struct usbdevfs_urb *u) {
    for (int i = 0; i < s->pakete; i++) {
        u->iso_frame_desc[i].length = (unsigned int) s->paketBytes;
        u->iso_frame_desc[i].actual_length = 0;
        u->iso_frame_desc[i].status = 0;
    }
    u->status = 0;
    u->actual_length = 0;
    if (ioctl(s->fd, USBDEVFS_SUBMITURB, u) < 0) return -errno;
    s->offen++;
    return 0;
}

static void freigeben(Iso *s) {
    if (!s) return;
    if (s->urbs) {
        for (int i = 0; i < s->anzahl; i++) {
            if (s->urbs[i]) {
                free(s->urbs[i]->buffer);
                free(s->urbs[i]);
            }
        }
        free(s->urbs);
    }
    free(s);
}

JNIEXPORT jlong JNICALL
Java_at_greenchili_surfmate_webcam_UvcIso_starten(JNIEnv *env, jclass cls, jint fd, jint endpunkt, jint paketBytes,
                                                  jint pakete, jint anzahl) {
    (void) env;
    (void) cls;
    if (fd < 0 || paketBytes <= 0 || paketBytes > 3 * 1024 * 16 || pakete <= 0 || pakete > 128 || anzahl <= 0
        || anzahl > 16) {
        return 0;
    }
    Iso *s = (Iso *) calloc(1, sizeof(Iso));
    if (!s) return 0;
    s->fd = fd;
    s->endpunkt = endpunkt;
    s->pakete = pakete;
    s->paketBytes = paketBytes;
    s->anzahl = anzahl;
    s->urbs = (struct usbdevfs_urb **) calloc((size_t) anzahl, sizeof(struct usbdevfs_urb *));
    if (!s->urbs) {
        freigeben(s);
        return 0;
    }
    for (int i = 0; i < anzahl; i++) {
        s->urbs[i] = urb_neu(s, i);
        if (!s->urbs[i]) {
            freigeben(s);
            return 0;
        }
    }
    for (int i = 0; i < anzahl; i++) {
        int r = abschicken(s, s->urbs[i]);
        if (r < 0) {
            LOGW("SUBMITURB %d fehlgeschlagen: %d", i, r);
            /* bereits abgeschickte zurückholen, dann frei */
            for (int k = 0; k < i; k++) ioctl(fd, USBDEVFS_DISCARDURB, s->urbs[k]);
            int rest = s->offen;
            for (int tries = 0; rest > 0 && tries < 50; tries++) {
                struct usbdevfs_urb *u = NULL;
                if (ioctl(fd, USBDEVFS_REAPURBNDELAY, &u) == 0 && u) {
                    rest--;
                } else {
                    struct pollfd p = {fd, POLLOUT, 0};
                    poll(&p, 1, 10);
                }
            }
            if (rest == 0) freigeben(s);   /* sonst lieber Speicherleck als Schreiben in freien Speicher */
            return 0;
        }
    }
    return (jlong) (intptr_t) s;
}

/*
 * Wartet bis zu wartenMs auf einen fertigen URB, kopiert dessen Teilpakete hintereinander nach daten und die Länge je
 * Teilpaket nach laengen (0 bei Fehlerstatus), schickt den URB wieder ab. Rückgabe: Zahl der Teilpakete, 0 bei
 * Zeitablauf, < 0 bei Fehler (z. B. -19 ENODEV = Kamera abgezogen).
 */
JNIEXPORT jint JNICALL
Java_at_greenchili_surfmate_webcam_UvcIso_lesen(JNIEnv *env, jclass cls, jlong griff, jbyteArray daten,
                                                jintArray laengen, jint wartenMs) {
    (void) cls;
    Iso *s = (Iso *) (intptr_t) griff;
    if (!s || !daten || !laengen) return -22;
    jsize platz = (*env)->GetArrayLength(env, daten);
    jsize nLaengen = (*env)->GetArrayLength(env, laengen);
    if (platz < s->pakete * s->paketBytes || nLaengen < s->pakete) return -22;

    struct usbdevfs_urb *u = NULL;
    if (ioctl(s->fd, USBDEVFS_REAPURBNDELAY, &u) < 0) {
        int e = errno;
        if (e != EAGAIN) return -e;
        struct pollfd p = {s->fd, POLLOUT | POLLWRNORM, 0};
        int r = poll(&p, 1, wartenMs);
        if (r <= 0) return 0;
        if (p.revents & (POLLERR | POLLHUP | POLLNVAL)) return -19;
        if (ioctl(s->fd, USBDEVFS_REAPURBNDELAY, &u) < 0) {
            e = errno;
            return e == EAGAIN ? 0 : -e;
        }
    }
    if (!u) return 0;
    s->offen--;
    if (u->status == -ENODEV || u->status == -ESHUTDOWN) return -19;

    jbyte *ziel = (*env)->GetPrimitiveArrayCritical(env, daten, NULL);
    jint *lz = (*env)->GetPrimitiveArrayCritical(env, laengen, NULL);
    if (!ziel || !lz) {
        if (lz) (*env)->ReleasePrimitiveArrayCritical(env, laengen, lz, 0);
        if (ziel) (*env)->ReleasePrimitiveArrayCritical(env, daten, ziel, 0);
        return -12;
    }
    int pos = 0;
    const unsigned char *quelle = (const unsigned char *) u->buffer;
    for (int i = 0; i < s->pakete; i++) {
        int n = (int) u->iso_frame_desc[i].actual_length;
        if (u->iso_frame_desc[i].status != 0 || n < 0 || n > s->paketBytes) n = 0;
        if (n > 0) memcpy(ziel + pos, quelle + (size_t) i * (size_t) s->paketBytes, (size_t) n);
        lz[i] = n;
        pos += n;
    }
    (*env)->ReleasePrimitiveArrayCritical(env, laengen, lz, 0);
    (*env)->ReleasePrimitiveArrayCritical(env, daten, ziel, 0);

    int r = abschicken(s, u);
    if (r < 0) return r == -ENODEV ? -19 : r;
    return s->pakete;
}

JNIEXPORT void JNICALL
Java_at_greenchili_surfmate_webcam_UvcIso_stoppen(JNIEnv *env, jclass cls, jlong griff) {
    (void) env;
    (void) cls;
    Iso *s = (Iso *) (intptr_t) griff;
    if (!s) return;
    for (int i = 0; i < s->anzahl; i++) ioctl(s->fd, USBDEVFS_DISCARDURB, s->urbs[i]);
    for (int tries = 0; s->offen > 0 && tries < 100; tries++) {
        struct usbdevfs_urb *u = NULL;
        if (ioctl(s->fd, USBDEVFS_REAPURBNDELAY, &u) == 0 && u) {
            s->offen--;
        } else if (errno == ENODEV) {
            /* Gerät weg: der Kernel hat die URBs beim Abziehen beendet */
            s->offen = 0;
        } else {
            struct pollfd p = {s->fd, POLLOUT, 0};
            poll(&p, 1, 10);
        }
    }
    if (s->offen > 0) {
        LOGW("%d URBs nicht zurückgeholt, Speicher bleibt belegt", s->offen);
        return;
    }
    freigeben(s);
}
