// === BAGIAN 1: INISIALISASI, GPS, KOORDINAT FAKE & ALAMAT ===
const canvas = document.getElementById('outputCanvas');
const ctx = canvas.getContext('2d');
const canvasWrapper = document.getElementById('canvasWrapper');
const sourceVideo = document.getElementById('sourceVideo');
const sourceImage = document.getElementById('sourceImage');

const gpsStatusBadge = document.getElementById('gpsStatusBadge');
const statusText = document.getElementById('statusText');
const processTimer = document.getElementById('processTimer');
const btnDownloadResult = document.getElementById('btnDownloadResult');
const btnTorch = document.getElementById('btnTorch');

const manualDate = document.getElementById('manualDate');
const manualTime = document.getElementById('manualTime');
const fullName = document.getElementById('fullName');
const addressText = document.getElementById('addressText');
const simulateGps = document.getElementById('simulateGps');
const fakeLatInput = document.getElementById('fakeLat');
const fakeLngInput = document.getElementById('fakeLng');
const moveFakeCoord = document.getElementById('moveFakeCoord');
const fontScale = document.getElementById('fontScale');
const fontScaleVal = document.getElementById('fontScaleVal');

const logoOpacity = document.getElementById('logoOpacity');
const logoOpacityVal = document.getElementById('logoOpacityVal');

const showMap = document.getElementById('showMap');
const mapScale = document.getElementById('mapScale');
const mapScaleVal = document.getElementById('mapScaleVal');
const mapOpacity = document.getElementById('mapOpacity');
const mapOpacityVal = document.getElementById('mapOpacityVal');

const dispCoord = document.getElementById('dispCoord');
const dispSpeed = document.getElementById('dispSpeed');
const dispAlt = document.getElementById('dispAlt');

const LOCKED_WIDTH = 720;
const LOCKED_HEIGHT = 1280;

let mediaMode = 'idle-box'; // 'idle-box' | 'web-camera' | 'gallery-image' | 'gallery-video'
let cameraActive = false;
let galleryActive = false;
let galleryMediaType = null; // 'image' | 'video' | null
let isSwitchingCamera = false;
let switchRequestId = 0;

// Buffer frame terakhir agar ganti kamera depan/belakang tetap bersambung tanpa jeda
const transitionFrameCanvas = document.createElement('canvas');
transitionFrameCanvas.width = LOCKED_WIDTH;
transitionFrameCanvas.height = LOCKED_HEIGHT;
const transitionFrameCtx = transitionFrameCanvas.getContext('2d');
let hasTransitionFrame = false;

let webCamStream = null;
let micStream = null;
let webFacingMode = 'environment';
let lampOn = false;
let logoImage = null;
let logoPosition = 'top-right';
let mapPosition = 'bottom-left';
let lastExport = null;

let gpsState = {
  lat: -6.4167,
  lng: 107.4567,
  speedKmh: 0.0,
  altitude: 25.0,
  accuracy: 3.0
};

let mapTileImg = null;
let lastTileKey = '';

let mediaRecorder = null;
let recordedChunks = [];
let isProcessingVideo = false;
let processStartTime = 0;
let processInterval = null;

window.onNativeStatus = function (msg) {
  statusText.textContent = msg;
};

window.onNativeLampState = function (isOn) {
  lampOn = Boolean(isOn);
  syncLampButtonUI();
};

function init() {
  canvas.width = LOCKED_WIDTH;
  canvas.height = LOCKED_HEIGHT;
  syncDateTimeNow();
  updateGpsUI();
  startGpsWatcher();
  loadMapTile(gpsState.lat, gpsState.lng);
  syncSourceButtonsUI();
  requestAnimationFrame(renderLoop);
}

function syncDateTimeNow() {
  const now = new Date();
  const yyyy = now.getFullYear();
  const mm = String(now.getMonth() + 1).padStart(2, '0');
  const dd = String(now.getDate()).padStart(2, '0');
  const hh = String(now.getHours()).padStart(2, '0');
  const min = String(now.getMinutes()).padStart(2, '0');
  const ss = String(now.getSeconds()).padStart(2, '0');

  manualDate.value = `${yyyy}-${mm}-${dd}`;
  manualTime.value = `${hh}:${min}:${ss}`;
}

document.getElementById('btnSyncNow').addEventListener('click', syncDateTimeNow);

function startGpsWatcher() {
  if (!('geolocation' in navigator)) {
    gpsStatusBadge.textContent = 'GPS Tidak Didukung';
    return;
  }

  navigator.geolocation.watchPosition(
    (pos) => {
      if (simulateGps.checked || gpsStatusBadge.textContent.includes('Fake')) return;
      const { latitude, longitude, speed, altitude, accuracy } = pos.coords;
      gpsState.lat = latitude;
      gpsState.lng = longitude;
      gpsState.speedKmh = speed !== null ? speed * 3.6 : 0;
      gpsState.altitude = altitude !== null ? altitude : 0;
      gpsState.accuracy = accuracy !== null ? accuracy : 3.0;

      gpsStatusBadge.textContent = 'GPS: Aktif';
      gpsStatusBadge.className = 'badge badge-ok';
      updateGpsUI();
    },
    (err) => {
      if (gpsStatusBadge.textContent.includes('Fake')) return;
      gpsStatusBadge.textContent = `GPS: ${err.message}`;
      gpsStatusBadge.className = 'badge badge-warn';
    },
    { enableHighAccuracy: true, maximumAge: 1000, timeout: 10000 }
  );
}

document.getElementById('btnApplyFakeCoord').addEventListener('click', () => {
  const parsedLat = parseFloat(fakeLatInput.value.replace(',', '.'));
  const parsedLng = parseFloat(fakeLngInput.value.replace(',', '.'));

  if (Number.isNaN(parsedLat) || Number.isNaN(parsedLng)) {
    statusText.textContent = 'Format Latitude / Longitude fake tidak valid.';
    return;
  }

  gpsState.lat = parsedLat;
  gpsState.lng = parsedLng;
  gpsState.speedKmh = 24.0;
  gpsState.altitude = 70.0;
  lastTileKey = '';
  gpsStatusBadge.textContent = 'GPS: Fake Aktif';
  gpsStatusBadge.className = 'badge badge-ok';
  updateGpsUI();
  statusText.textContent = `Koordinat fake dipasang: ${gpsState.lat.toFixed(6)}, ${gpsState.lng.toFixed(6)}`;
});

setInterval(() => {
  const isFakeMode = simulateGps.checked || gpsStatusBadge.textContent.includes('Fake');
  if (!isFakeMode || !moveFakeCoord.checked) return;

  gpsState.lat -= 0.000045 + (Math.random() - 0.5) * 0.00003;
  gpsState.lng += 0.000055 + (Math.random() - 0.5) * 0.00003;
  gpsState.speedKmh = Math.max(5, Math.min(65, gpsState.speedKmh + (Math.random() - 0.48) * 6));
  gpsState.altitude = Math.max(10, gpsState.altitude + (Math.random() - 0.5) * 1.5);
  gpsState.accuracy = 2.5 + Math.random() * 2.0;

  fakeLatInput.value = gpsState.lat.toFixed(6);
  fakeLngInput.value = gpsState.lng.toFixed(6);

  gpsStatusBadge.textContent = 'GPS: Fake Bergerak';
  gpsStatusBadge.className = 'badge badge-ok';
  updateGpsUI();
}, 1200);

function updateGpsUI() {
  dispCoord.textContent = `${gpsState.lat.toFixed(6)}, ${gpsState.lng.toFixed(6)}`;
  dispSpeed.textContent = `${gpsState.speedKmh.toFixed(1)} km/h`;
  dispAlt.textContent = `${gpsState.altitude.toFixed(1)} m`;
  loadMapTile(gpsState.lat, gpsState.lng);
}

document.getElementById('btnFetchAddress').addEventListener('click', async () => {
  statusText.textContent = 'Mengambil alamat dari koordinat...';
  try {
    const url = `https://nominatim.openstreetmap.org/reverse?format=json&lat=${gpsState.lat}&lon=${gpsState.lng}&zoom=18&addressdetails=1`;
    const res = await fetch(url);
    const data = await res.json();
    if (data && data.display_name) {
      addressText.value = data.display_name;
      statusText.textContent = 'Alamat berhasil diperbarui.';
    }
  } catch (e) {
    statusText.textContent = 'Gagal memuat alamat otomatis (cek koneksi internet).';
  }
});
// === BAGIAN 2: KAMERA MANTAP, FOTO KAMERA MASUK KE CANVAS & LAMPU ===
const btnStartCam = document.getElementById('btnStartCam');
const galleryInputEl = document.getElementById('galleryInput');
const sourceControlsEl = document.querySelector('.source-controls');

const btnToggleGallery = document.createElement('button');
btnToggleGallery.type = 'button';
btnToggleGallery.id = 'btnToggleGallery';
btnToggleGallery.className = 'btn btn-secondary';
btnToggleGallery.textContent = 'Galeri: OFF';

const galleryLabelEl = document.querySelector('label[for="galleryInput"]');
if (galleryLabelEl && galleryLabelEl.parentElement) {
  galleryLabelEl.parentElement.insertBefore(btnToggleGallery, galleryLabelEl.nextSibling);
} else if (sourceControlsEl) {
  sourceControlsEl.appendChild(btnToggleGallery);
}

function syncSourceButtonsUI() {
  if (cameraActive) {
    btnStartCam.textContent = 'Kamera: ON';
    btnStartCam.classList.remove('btn-primary');
    btnStartCam.classList.add('btn-success');
  } else {
    btnStartCam.textContent = 'Kamera: OFF';
    btnStartCam.classList.remove('btn-success');
    btnStartCam.classList.add('btn-primary');
  }

  if (galleryActive) {
    btnToggleGallery.textContent = 'Galeri: ON';
    btnToggleGallery.classList.remove('btn-secondary');
    btnToggleGallery.classList.add('btn-accent');
  } else {
    btnToggleGallery.textContent = 'Galeri: OFF';
    btnToggleGallery.classList.remove('btn-accent');
    btnToggleGallery.classList.add('btn-secondary');
  }
}

function captureCurrentMediaToTransitionBuffer() {
  if (
    (mediaMode === 'web-camera' || mediaMode === 'gallery-video') &&
    sourceVideo.videoWidth &&
    sourceVideo.videoHeight
  ) {
    transitionFrameCtx.clearRect(0, 0, LOCKED_WIDTH, LOCKED_HEIGHT);
    const scale = Math.max(
      LOCKED_WIDTH / sourceVideo.videoWidth,
      LOCKED_HEIGHT / sourceVideo.videoHeight
    );
    const dw = sourceVideo.videoWidth * scale;
    const dh = sourceVideo.videoHeight * scale;
    transitionFrameCtx.drawImage(
      sourceVideo,
      (LOCKED_WIDTH - dw) / 2,
      (LOCKED_HEIGHT - dh) / 2,
      dw,
      dh
    );
    hasTransitionFrame = true;
  } else if (canvas.width && canvas.height) {
    transitionFrameCtx.clearRect(0, 0, LOCKED_WIDTH, LOCKED_HEIGHT);
    transitionFrameCtx.drawImage(canvas, 0, 0, LOCKED_WIDTH, LOCKED_HEIGHT);
    hasTransitionFrame = true;
  }
}

function latLngToTile(lat, lng, zoom) {
  const n = Math.pow(2, zoom);
  const xtile = Math.floor(((lng + 180) / 360) * n);
  const latRad = (lat * Math.PI) / 180;
  const ytile = Math.floor(
    ((1 - Math.log(Math.tan(latRad) + 1 / Math.cos(latRad)) / Math.PI) / 2) * n
  );
  return { x: xtile, y: ytile };
}

function loadMapTile(lat, lng) {
  const zoom = 16;
  const { x, y } = latLngToTile(lat, lng, zoom);
  const key = `${zoom}/${x}/${y}`;
  if (key === lastTileKey) return;
  lastTileKey = key;

  const img = new Image();
  img.crossOrigin = 'anonymous';
  img.onload = () => {
    mapTileImg = img;
  };
  img.src = `https://tile.openstreetmap.org/${zoom}/${x}/${y}.png`;
}

document.getElementById('btnRefreshMap').addEventListener('click', () => {
  lastTileKey = '';
  loadMapTile(gpsState.lat, gpsState.lng);
});

async function applyHardwareTorch(enable) {
  const wantTorch = Boolean(enable);
  const isFront = webFacingMode === 'user';

  if (webCamStream && !isFront) {
    const tracks = webCamStream.getVideoTracks();
    for (const track of tracks) {
      if (typeof track.applyConstraints === 'function') {
        try {
          await track.applyConstraints({ advanced: [{ torch: wantTorch }] });
        } catch (_) {
          try {
            await track.applyConstraints({ torch: wantTorch });
          } catch (_) {}
        }
      }
    }
  }

  if (window.NativeBridge && typeof window.NativeBridge.setTorch === 'function') {
    try {
      window.NativeBridge.setTorch(wantTorch, isFront);
    } catch (_) {
      try {
        window.NativeBridge.setTorch(wantTorch);
      } catch (__) {}
    }
  }
}

function syncLampButtonUI() {
  if (lampOn) {
    btnTorch.textContent = '⚡ Lampu: ON';
    btnTorch.classList.add('active');
    canvasWrapper.classList.add('lamp-screen-boost');
  } else {
    btnTorch.textContent = '⚡ Lampu: OFF';
    btnTorch.classList.remove('active');
    canvasWrapper.classList.remove('lamp-screen-boost');
  }
}

btnTorch.addEventListener('click', async () => {
  lampOn = !lampOn;
  syncLampButtonUI();
  await applyHardwareTorch(lampOn);
  statusText.textContent = lampOn ? 'Lampu: ON.' : 'Lampu: OFF.';
});

function stopStreamOnly(streamToStop) {
  if (!streamToStop) return;
  streamToStop.getTracks().forEach((t) => {
    try {
      t.stop();
    } catch (_) {}
  });
}

function stopWebCamera(clearState = true) {
  const oldStream = webCamStream;
  webCamStream = null;
  stopStreamOnly(oldStream);

  if (!isProcessingVideo && micStream) {
    stopStreamOnly(micStream);
    micStream = null;
  }

  if (clearState) {
    cameraActive = false;
    isSwitchingCamera = false;
    hasTransitionFrame = false;
    if (mediaMode === 'web-camera') {
      sourceVideo.pause();
      sourceVideo.srcObject = null;
      mediaMode = galleryActive ? (galleryMediaType === 'video' ? 'gallery-video' : 'gallery-image') : 'idle-box';
    }
    syncSourceButtonsUI();
  }
}

function turnOffGallery(clearMediaSource = false) {
  galleryActive = false;
  if (galleryMediaType === 'video') {
    sourceVideo.pause();
    if (clearMediaSource) {
      sourceVideo.removeAttribute('src');
      sourceVideo.load();
    }
  }
  if (!cameraActive) {
    mediaMode = 'idle-box';
  }
  syncSourceButtonsUI();
}

function activateGalleryMedia() {
  stopWebCamera(true);
  if (galleryMediaType === 'video' && sourceVideo.src) {
    galleryActive = true;
    cameraActive = false;
    mediaMode = 'gallery-video';
    sourceVideo.muted = false;
    sourceVideo.play().catch(() => {});
    syncSourceButtonsUI();
    statusText.textContent = 'Galeri: ON (Video aktif).';
    return true;
  }
  if (galleryMediaType === 'image' && sourceImage.src) {
    galleryActive = true;
    cameraActive = false;
    mediaMode = 'gallery-image';
    syncSourceButtonsUI();
    statusText.textContent = 'Galeri: ON (Foto aktif).';
    return true;
  }
  return false;
}

window.onNativeMediaPicked = function (url, label) {
  if (!url) return;
  loadMediaUrl(url, label || 'Hasil Kamera');
};

function applyLoadedImage(url, labelName) {
  sourceVideo.pause();
  sourceVideo.removeAttribute('src');
  sourceVideo.srcObject = null;
  cameraActive = false;
  isSwitchingCamera = false;
  hasTransitionFrame = false;

  const activateImageState = () => {
    galleryMediaType = 'image';
    galleryActive = true;
    cameraActive = false;
    mediaMode = 'gallery-image';
    syncSourceButtonsUI();
    statusText.textContent = `Galeri: ON — Foto dimuat: ${labelName}.`;
  };

  sourceImage.onload = async () => {
    try {
      if (typeof sourceImage.decode === 'function') {
        await sourceImage.decode();
      }
    } catch (_) {}
    activateImageState();
  };
  sourceImage.onerror = () => {
    activateImageState();
  };
  sourceImage.src = url;
  setTimeout(() => {
    if (sourceImage.src === url && sourceImage.complete && sourceImage.naturalWidth > 0) {
      activateImageState();
    }
  }, 150);
}

function loadMediaUrl(url, labelName) {
  stopWebCamera(true);
  const lower = `${url || ''} ${labelName || ''}`.toLowerCase();
  const isVideo =
    /\.(mp4|3gp|mkv|webm|mov|avi)(\?|$)/i.test(lower) ||
    lower.includes('video') ||
    lower.includes('/vid_');

  if (isVideo) {
    sourceImage.removeAttribute('src');
    sourceVideo.srcObject = null;
    sourceVideo.src = url;
    sourceVideo.loop = true;
    sourceVideo.muted = false;
    sourceVideo.onloadedmetadata = () => {
      galleryMediaType = 'video';
      galleryActive = true;
      cameraActive = false;
      mediaMode = 'gallery-video';
      syncSourceButtonsUI();
      sourceVideo.play().catch(() => {});
      statusText.textContent = `Galeri: ON — Video dimuat: ${labelName}.`;
    };
  } else {
    applyLoadedImage(url, labelName);
  }
}

async function ensureMicStream(forceFresh = false) {
  if (!forceFresh && micStream && micStream.active && micStream.getAudioTracks().some((t) => t.readyState === 'live')) {
    return micStream;
  }
  if (forceFresh && micStream) {
    stopStreamOnly(micStream);
    micStream = null;
  }
  if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) return null;
  try {
    micStream = await navigator.mediaDevices.getUserMedia({
      audio: { echoCancellation: false, noiseSuppression: false, autoGainControl: true },
      video: false
    });
    return micStream;
  } catch (_) {
    try {
      micStream = await navigator.mediaDevices.getUserMedia({ audio: true, video: false });
      return micStream;
    } catch (__) {
      return null;
    }
  }
}

async function findDeviceIdByFacing(facingMode) {
  if (!navigator.mediaDevices || !navigator.mediaDevices.enumerateDevices) return null;
  try {
    const devices = await navigator.mediaDevices.enumerateDevices();
    const cams = devices.filter((d) => d.kind === 'videoinput');
    if (!cams.length) return null;

    const wantFront = facingMode === 'user';
    const matched = cams.find((d) => {
      const label = (d.label || '').toLowerCase();
      return wantFront
        ? label.includes('front') || label.includes('depan') || label.includes('user') || label.includes('0')
        : label.includes('back') || label.includes('rear') || label.includes('belakang') || label.includes('environment') || label.includes('1');
    });
    if (matched && matched.deviceId) return matched.deviceId;
    if (cams.length > 1) {
      return wantFront ? cams[cams.length - 1].deviceId : cams[0].deviceId;
    }
    return cams[0].deviceId || null;
  } catch (_) {
    return null;
  }
}

async function requestCameraStreamFast(facingMode) {
  const attempts = [
    { video: { facingMode: facingMode }, audio: false },
    { video: { facingMode: { ideal: facingMode } }, audio: false },
    { video: { facingMode: { exact: facingMode } }, audio: false }
  ];

  for (const constraints of attempts) {
    try {
      return await navigator.mediaDevices.getUserMedia(constraints);
    } catch (_) {}
  }

  const deviceId = await findDeviceIdByFacing(facingMode);
  if (deviceId) {
    try {
      return await navigator.mediaDevices.getUserMedia({
        video: { deviceId: { exact: deviceId } },
        audio: false
      });
    } catch (_) {}
  }

  return await navigator.mediaDevices.getUserMedia({ video: true, audio: false });
}

async function openCameraView(isSwitch = false, prevFacingMode = webFacingMode) {
  const reqId = ++switchRequestId;
  galleryActive = false;
  if (mediaMode === 'gallery-video') {
    sourceVideo.pause();
  }
  syncSourceButtonsUI();

  if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) {
    statusText.textContent = 'Kamera tidak tersedia di perangkat ini.';
    return;
  }

  const previousStream = webCamStream;
  if (isSwitch && cameraActive) {
    captureCurrentMediaToTransitionBuffer();
    isSwitchingCamera = true;
  }
  stopStreamOnly(previousStream);
  webCamStream = null;
  await new Promise((r) => setTimeout(r, 80));

  try {
    const nextStream = await requestCameraStreamFast(webFacingMode);
    if (reqId !== switchRequestId) {
      stopStreamOnly(nextStream);
      return;
    }

    webCamStream = nextStream;
    galleryActive = false;
    sourceVideo.removeAttribute('src');
    sourceVideo.srcObject = null;
    sourceVideo.srcObject = nextStream;
    sourceVideo.muted = true;
    sourceVideo.playsInline = true;
    await sourceVideo.play();

    await new Promise((resolve) => {
      let done = false;
      const finish = () => {
        if (done) return;
        done = true;
        sourceVideo.removeEventListener('playing', finish);
        sourceVideo.removeEventListener('loadeddata', finish);
        resolve();
      };
      if (sourceVideo.readyState >= 2 && sourceVideo.videoWidth > 0 && sourceVideo.videoHeight > 0) {
        requestAnimationFrame(() => finish());
        return;
      }
      sourceVideo.addEventListener('playing', () => requestAnimationFrame(finish), { once: true });
      sourceVideo.addEventListener('loadeddata', () => requestAnimationFrame(finish), { once: true });
      setTimeout(finish, 350);
    });

    if (reqId !== switchRequestId) return;

    isSwitchingCamera = false;
    hasTransitionFrame = false;
    cameraActive = true;
    galleryActive = false;
    mediaMode = 'web-camera';
    syncSourceButtonsUI();
    if (lampOn) {
      await applyHardwareTorch(true);
    }
    statusText.textContent =
      webFacingMode === 'user' ? 'Kamera: ON (Depan).' : 'Kamera: ON (Belakang).';
  } catch (_) {
    if (reqId !== switchRequestId) return;

    if (isSwitch && prevFacingMode !== webFacingMode) {
      webFacingMode = prevFacingMode;
      try {
        const fallbackStream = await requestCameraStreamFast(webFacingMode);
        webCamStream = fallbackStream;
        sourceVideo.removeAttribute('src');
        sourceVideo.srcObject = fallbackStream;
        sourceVideo.muted = true;
        sourceVideo.playsInline = true;
        await sourceVideo.play();
        isSwitchingCamera = false;
        hasTransitionFrame = false;
        cameraActive = true;
        galleryActive = false;
        mediaMode = 'web-camera';
        syncSourceButtonsUI();
        return;
      } catch (_) {}
    }

    isSwitchingCamera = false;
    hasTransitionFrame = false;
    cameraActive = false;
    galleryActive = false;
    mediaMode = 'idle-box';
    syncSourceButtonsUI();
    statusText.textContent = 'Kamera: OFF.';
  }
}

btnStartCam.addEventListener('click', () => {
  if (cameraActive) {
    switchRequestId++;
    stopWebCamera(true);
    mediaMode = 'idle-box';
    statusText.textContent = 'Kamera: OFF.';
  } else {
    openCameraView(false, webFacingMode);
  }
});

btnToggleGallery.addEventListener('click', () => {
  if (galleryActive) {
    turnOffGallery(false);
    statusText.textContent = 'Galeri: OFF.';
  } else {
    if (!activateGalleryMedia()) {
      galleryInputEl.click();
    }
  }
});

document.getElementById('btnSwitchCam').addEventListener('click', () => {
  const prevFacing = webFacingMode;
  webFacingMode = webFacingMode === 'environment' ? 'user' : 'environment';
  if (!cameraActive) {
    openCameraView(false, prevFacing);
    return;
  }
  openCameraView(true, prevFacing);
});

galleryInputEl.addEventListener('change', (e) => {
  const file = e.target.files && e.target.files[0];
  if (!file) return;

  turnOffGallery(false);
  stopWebCamera(true);

  const lowerName = (file.name || '').toLowerCase();
  const isImage =
    file.type.startsWith('image/') ||
    /\.(jpg|jpeg|png|webp|gif|heic|heif)$/i.test(lowerName);
  const isVideo =
    file.type.startsWith('video/') ||
    /\.(mp4|3gp|mkv|webm|mov|avi)$/i.test(lowerName);

  const url = URL.createObjectURL(file);

  if (isImage) {
    applyLoadedImage(url, file.name);
  } else if (isVideo) {
    sourceImage.removeAttribute('src');
    sourceVideo.src = url;
    sourceVideo.loop = true;
    sourceVideo.muted = false;
    sourceVideo.onloadedmetadata = () => {
      galleryMediaType = 'video';
      galleryActive = true;
      cameraActive = false;
      mediaMode = 'gallery-video';
      syncSourceButtonsUI();
      sourceVideo.play().catch(() => {});
      statusText.textContent = `Galeri: ON — Video galeri dimuat: ${file.name}.`;
    };
  } else {
    loadMediaUrl(url, file.name);
  }
  e.target.value = '';
});

document.getElementById('logoInput').addEventListener('change', (e) => {
  const file = e.target.files && e.target.files[0];
  if (!file) return;
  const img = new Image();
  img.onload = () => {
    logoImage = img;
    statusText.textContent = 'Logo berhasil dipasang.';
  };
  img.src = URL.createObjectURL(file);
  e.target.value = '';
});

document.getElementById('btnClearLogo').addEventListener('click', () => {
  logoImage = null;
});

document.querySelectorAll('#logoPosGrid .pos-btn').forEach((btn) => {
  btn.addEventListener('click', () => {
    document.querySelectorAll('#logoPosGrid .pos-btn').forEach((b) => b.classList.remove('active'));
    btn.classList.add('active');
    logoPosition = btn.dataset.pos;
  });
});

document.querySelectorAll('#mapPosGrid .pos-btn').forEach((btn) => {
  btn.addEventListener('click', () => {
    document.querySelectorAll('#mapPosGrid .pos-btn').forEach((b) => b.classList.remove('active'));
    btn.classList.add('active');
    mapPosition = btn.dataset.pos;
  });
});

fontScale.addEventListener('input', () => {
  fontScaleVal.textContent = `${fontScale.value}%`;
});

logoOpacity.addEventListener('input', () => {
  logoOpacityVal.textContent = `${logoOpacity.value}%`;
});

mapScale.addEventListener('input', () => {
  mapScaleVal.textContent = `${mapScale.value}%`;
});

mapOpacity.addEventListener('input', () => {
  mapOpacityVal.textContent = `${mapOpacity.value}%`;
});
                      // === BAGIAN 3: RENDER FOTO/KAMERA + OVERLAY & SUARA REKAMAN ===
let audioCtxForRecord = null;
let audioDestForRecord = null;
let galleryAudioSourceNode = null;
let connectedVideoEl = null;
let manualTimeOverride = false;
let frameRequestTimer = null;
let nativeVideoActive = false;

manualTime.addEventListener('input', () => {
  manualTimeOverride = true;
});

document.getElementById('btnSyncNow').addEventListener('click', () => {
  manualTimeOverride = false;
  syncDateTimeNow();
});

function tickLiveClockIfNeeded() {
  if (manualTimeOverride) return;
  const now = new Date();
  const hh = String(now.getHours()).padStart(2, '0');
  const min = String(now.getMinutes()).padStart(2, '0');
  const ss = String(now.getSeconds()).padStart(2, '0');
  manualTime.value = `${hh}:${min}:${ss}`;
}

function calcPosXY(pos, itemW, itemH, canvasW, canvasH, pad) {
  let x = pad;
  let y = pad;
  if (pos.includes('center')) x = (canvasW - itemW) / 2;
  if (pos.includes('right')) x = canvasW - itemW - pad;
  if (pos.includes('bottom')) y = canvasH - itemH - pad;
  return { x, y };
}

function formatCoordCompact(lat, lng, acc = 3.0) {
  const latHem = lat < 0 ? 'S' : 'N';
  const lngHem = lng < 0 ? 'W' : 'E';
  const latAbs = Math.abs(lat).toFixed(4).replace('.', ',');
  const lngAbs = Math.abs(lng).toFixed(4).replace('.', ',');
  const accStr = Number(acc).toFixed(2).replace('.', ',');
  return `${latAbs}${latHem} ${lngAbs}${lngHem} ±${accStr}m`;
}

function formatFullDateTimeId(dateVal, timeVal) {
  const days = ['Minggu', 'Senin', 'Selasa', 'Rabu', 'Kamis', 'Jumat', 'Sabtu'];
  const months = [
    'Januari', 'Februari', 'Maret', 'April', 'Mei', 'Juni',
    'Juli', 'Agustus', 'September', 'Oktober', 'November', 'Desember'
  ];

  const [y, m, d] = (dateVal || '2026-11-30').split('-').map(Number);
  const dt = new Date(y, (m || 1) - 1, d || 1);
  const dayName = days[dt.getDay()] || '';
  const monthName = months[(m || 1) - 1] || '';
  const timeStr = timeVal || '23:40:00';
  return `${dayName}, ${d} ${monthName} ${y} ${timeStr}`;
}

function drawRedPin(context, x, y, size) {
  context.save();
  context.fillStyle = '#ef4444';
  context.strokeStyle = '#ffffff';
  context.lineWidth = 2;

  context.beginPath();
  context.arc(x, y - size * 0.6, size * 0.45, Math.PI, 0, false);
  context.lineTo(x, y);
  context.closePath();
  context.fill();
  context.stroke();

  context.fillStyle = '#ffffff';
  context.beginPath();
  context.arc(x, y - size * 0.6, size * 0.16, 0, Math.PI * 2);
  context.fill();
  context.restore();
}

function drawMediaCover(mediaEl, srcW, srcH) {
  if (!srcW || !srcH) return;
  const cw = canvas.width;
  const ch = canvas.height;
  const scale = Math.max(cw / srcW, ch / srcH);
  const drawW = srcW * scale;
  const drawH = srcH * scale;
  const offsetX = (cw - drawW) / 2;
  const offsetY = (ch - drawH) / 2;
  ctx.drawImage(mediaEl, offsetX, offsetY, drawW, drawH);
}

function renderFrameOnce() {
  tickLiveClockIfNeeded();
  if (canvas.width !== LOCKED_WIDTH || canvas.height !== LOCKED_HEIGHT) {
    canvas.width = LOCKED_WIDTH;
    canvas.height = LOCKED_HEIGHT;
  }
  ctx.clearRect(0, 0, canvas.width, canvas.height);

  if (isSwitchingCamera && hasTransitionFrame) {
    ctx.save();
    ctx.globalAlpha = 1;
    ctx.filter = lampOn ? 'brightness(1.85) contrast(1.15)' : 'none';
    ctx.drawImage(transitionFrameCanvas, 0, 0, canvas.width, canvas.height);
    ctx.restore();
  } else {
    ctx.fillStyle = '#1e293b';
    ctx.fillRect(0, 0, canvas.width, canvas.height);

    if (
      cameraActive &&
      mediaMode === 'web-camera' &&
      !galleryActive &&
      sourceVideo.srcObject &&
      sourceVideo.readyState >= 2 &&
      sourceVideo.videoWidth &&
      sourceVideo.videoHeight
    ) {
      ctx.save();
      ctx.globalAlpha = 1;
      ctx.filter = lampOn ? 'brightness(1.85) contrast(1.15)' : 'none';
      drawMediaCover(sourceVideo, sourceVideo.videoWidth, sourceVideo.videoHeight);
      ctx.restore();
    } else if (
      galleryActive &&
      !cameraActive &&
      mediaMode === 'gallery-video' &&
      !sourceVideo.srcObject &&
      sourceVideo.videoWidth &&
      sourceVideo.videoHeight
    ) {
      ctx.save();
      ctx.globalAlpha = 1;
      ctx.filter = lampOn ? 'brightness(1.85) contrast(1.15)' : 'none';
      drawMediaCover(sourceVideo, sourceVideo.videoWidth, sourceVideo.videoHeight);
      ctx.restore();
    } else if (
      galleryActive &&
      !cameraActive &&
      mediaMode === 'gallery-image' &&
      sourceImage.complete &&
      sourceImage.naturalWidth &&
      sourceImage.naturalHeight
    ) {
      ctx.save();
      ctx.globalAlpha = 1;
      ctx.filter = lampOn ? 'brightness(1.85) contrast(1.15)' : 'none';
      drawMediaCover(sourceImage, sourceImage.naturalWidth, sourceImage.naturalHeight);
      ctx.restore();
    }
  }

  drawOverlays();
}

function renderLoop() {
  renderFrameOnce();
  requestAnimationFrame(renderLoop);
}

function drawOverlays() {
  const w = canvas.width;
  const h = canvas.height;
  const minSide = Math.min(w, h);
  const pad = Math.max(8, Math.round(minSide * 0.015));
  const textScale = Number(fontScale.value) / 100;

  ctx.filter = 'none';
  ctx.globalAlpha = 1;
  ctx.globalCompositeOperation = 'source-over';
  ctx.shadowColor = 'transparent';
  ctx.shadowBlur = 0;
  ctx.shadowOffsetX = 0;
  ctx.shadowOffsetY = 0;

  if (logoImage) {
    const logoW = Math.round(minSide * 0.24);
    const ratio = logoImage.naturalHeight / logoImage.naturalWidth;
    const logoH = Math.round(logoW * ratio);
    const { x: lx, y: ly } = calcPosXY(logoPosition, logoW, logoH, w, h, pad);

    ctx.save();
    ctx.globalAlpha = Number(logoOpacity.value) / 100;
    ctx.drawImage(logoImage, lx, ly, logoW, logoH);
    ctx.restore();
  }

  if (showMap.checked) {
    const mScale = Number(mapScale.value) / 100;
    const mapCardSize = Math.round(minSide * 0.25 * mScale);
    const { x: mapCardX, y: mapCardY } = calcPosXY(mapPosition, mapCardSize, mapCardSize, w, h, pad);
    const borderW = 0;

    ctx.save();
    ctx.globalAlpha = Number(mapOpacity.value) / 100;

    const innerX = mapCardX + borderW;
    const innerY = mapCardY + borderW;
    const innerW = mapCardSize - borderW * 2;
    const innerH = mapCardSize - borderW * 2;

    ctx.beginPath();
    ctx.rect(innerX, innerY, innerW, innerH);
    ctx.clip();

    if (mapTileImg) {
      ctx.drawImage(mapTileImg, innerX, innerY, innerW, innerH);
    } else {
      ctx.fillStyle = '#e2e8f0';
      ctx.fillRect(innerX, innerY, innerW, innerH);
    }

    drawRedPin(ctx, innerX + innerW / 2, innerY + innerH / 2, Math.max(20, innerW * 0.26));
    ctx.restore();
  }

  const rawFont = minSide * 0.024 * textScale;
  const baseFont = Math.max(13, Math.min(28, Math.round(rawFont)));
  const lineHeight = Math.round(baseFont * 1.24);

  const dateTimeLine = formatFullDateTimeId(manualDate.value, manualTime.value);
  const coordLine = formatCoordCompact(gpsState.lat, gpsState.lng, gpsState.accuracy);
  const addressParts = (addressText.value || '')
    .split(',')
    .map((s) => s.trim())
    .filter(Boolean)
    .slice(0, 2);

  const altLine = `Altitude:${gpsState.altitude.toFixed(1)}msnm`;
  const speedLine = `Speed:${gpsState.speedKmh.toFixed(1)}km/h`;
  const nameLine = fullName.value.trim() || '-';

  const textLines = [dateTimeLine, coordLine, ...addressParts, altLine, speedLine, nameLine];
  const rightX = w - pad;
  const totalTextH = textLines.length * lineHeight;
  let currentY = h - pad - totalTextH + baseFont * 0.85;

  ctx.save();
  ctx.globalAlpha = 1;
  ctx.filter = 'none';
  ctx.shadowColor = 'transparent';
  ctx.shadowBlur = 0;
  ctx.shadowOffsetX = 0;
  ctx.shadowOffsetY = 0;
  ctx.textAlign = 'right';
  ctx.textBaseline = 'alphabetic';
  ctx.fillStyle = '#ffffff';
  ctx.font = `400 ${baseFont}px sans-serif`;

  for (const line of textLines) {
    ctx.fillText(line, rightX, currentY);
    currentY += lineHeight;
  }
  ctx.restore();
}

function triggerFileDownload(blob, filename, labelText) {
  const isVideo = /\.(mp4|webm|3gp|mkv|mov)$/i.test(filename || '');

  if (window.NativeBridge && typeof window.NativeBridge.saveMediaToGallery === 'function') {
    statusText.textContent = `Menyimpan ${filename} ke Galeri...`;
    const reader = new FileReader();
    reader.onloadend = () => {
      try {
        const resultStr = String(reader.result || '');
        window.NativeBridge.saveMediaToGallery(resultStr, filename, isVideo);
      } catch (err) {
        statusText.textContent = 'Gagal mengirim file ke Galeri: ' + err.message;
      }
    };
    reader.readAsDataURL(blob);
    return;
  }

  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = filename;
  a.style.display = 'none';
  document.body.appendChild(a);
  a.click();

  setTimeout(() => {
    document.body.removeChild(a);
  }, 500);

  statusText.innerHTML = `${labelText} — <a href="${url}" download="${filename}" style="color:#38bdf8;font-weight:700;text-decoration:underline;">Klik di sini jika belum terunduh</a>`;
}

btnDownloadResult.addEventListener('click', () => {
  if (!lastExport || !lastExport.blob) {
    statusText.textContent = 'Belum ada hasil. Klik "Simpan Foto" atau "Proses Video" dulu.';
    return;
  }
  triggerFileDownload(lastExport.blob, lastExport.filename, lastExport.label);
});

document.getElementById('btnCapturePhoto').addEventListener('click', () => {
  try {
    canvas.toBlob(
      (blob) => {
        if (!blob) {
          statusText.textContent = 'Gagal membuat file foto.';
          return;
        }
        const filename = `Timestamp_Foto_${Date.now()}.jpg`;
        const label = 'Foto ber-timestamp siap diunduh';
        lastExport = { blob, filename, label };
        btnDownloadResult.disabled = false;
        triggerFileDownload(blob, filename, label);
      },
      'image/jpeg',
      0.95
    );
  } catch (err) {
    statusText.textContent = 'Gagal mengekspor foto: ' + err.message;
  }
});

function getSupportedVideoMimeType() {
  const candidates = [
    'video/webm;codecs=vp8,opus',
    'video/webm;codecs=vp9,opus',
    'video/webm',
    'video/mp4'
  ];
  if (typeof MediaRecorder === 'undefined') return '';
  for (const type of candidates) {
    if (MediaRecorder.isTypeSupported(type)) return type;
  }
  return '';
}

async function attachAudioToCanvasStream(canvasStream) {
  let hasAudio = false;
  const AudioCtx = window.AudioContext || window.webkitAudioContext;

  const activeMic = await ensureMicStream(true);
  const micTracks = activeMic ? activeMic.getAudioTracks().filter((t) => t.readyState === 'live') : [];
  micTracks.forEach((t) => {
    t.enabled = true;
  });

  if (AudioCtx && (micTracks.length > 0 || (mediaMode === 'gallery-video' && sourceVideo.src))) {
    try {
      if (!audioCtxForRecord || audioCtxForRecord.state === 'closed') {
        audioCtxForRecord = new AudioCtx();
        audioDestForRecord = audioCtxForRecord.createMediaStreamDestination();
      }
      if (audioCtxForRecord.state === 'suspended') {
        await audioCtxForRecord.resume();
      }

      if (micTracks.length > 0) {
        const micSource = audioCtxForRecord.createMediaStreamSource(new MediaStream(micTracks));
        const micGain = audioCtxForRecord.createGain();
        micGain.gain.value = 1.8;
        micSource.connect(micGain);
        micGain.connect(audioDestForRecord);
      }

      if (mediaMode === 'gallery-video' && sourceVideo.src) {
        if (!galleryAudioSourceNode || connectedVideoEl !== sourceVideo) {
          galleryAudioSourceNode = audioCtxForRecord.createMediaElementSource(sourceVideo);
          galleryAudioSourceNode.connect(audioDestForRecord);
          galleryAudioSourceNode.connect(audioCtxForRecord.destination);
          connectedVideoEl = sourceVideo;
        }
      }

      audioDestForRecord.stream.getAudioTracks().forEach((track) => {
        track.enabled = true;
        if (!canvasStream.getAudioTracks().some((t) => t.id === track.id)) {
          canvasStream.addTrack(track);
          hasAudio = true;
        }
      });
    } catch (_) {}
  }

  if (!hasAudio && micTracks.length > 0) {
    micTracks.forEach((track) => {
      if (!canvasStream.getAudioTracks().some((t) => t.id === track.id)) {
        canvasStream.addTrack(track);
        hasAudio = true;
      }
    });
  }

  return hasAudio;
}

function cleanupRecordingAudio() {
  if (!cameraActive && micStream) {
    stopStreamOnly(micStream);
    micStream = null;
  }
}

document.getElementById('btnProcessVideo').addEventListener('click', () => {
  if (!isProcessingVideo) startVideoProcessing();
  else stopVideoProcessing();
});

async function startVideoProcessing() {
  const useNativeCamRecord =
    cameraActive &&
    mediaMode === 'web-camera' &&
    window.NativeBridge &&
    typeof window.NativeBridge.startNativeVideoRecord === 'function';

  if (useNativeCamRecord) {
    const isFront = webFacingMode === 'user';
    const overlaySummary = [
      formatFullDateTimeId(manualDate.value, manualTime.value),
      formatCoordCompact(gpsState.lat, gpsState.lng, gpsState.accuracy),
      (addressText.value || '').split(',').map((s) => s.trim()).filter(Boolean).slice(0, 2).join(', '),
      fullName.value.trim() || '-'
    ]
      .filter(Boolean)
      .join(' | ');

    stopWebCamera(true);
    try {
      window.NativeBridge.startNativeVideoRecord(overlaySummary, isFront);
    } catch (_) {}

    nativeVideoActive = true;
    isProcessingVideo = true;
    processStartTime = Date.now();
    processTimer.classList.remove('hidden');
    document.getElementById('btnProcessVideo').textContent = 'Selesai & Unduh';
    statusText.textContent = 'Merekam video + suara mikrofon native...';

    processInterval = setInterval(() => {
      const sec = Math.floor((Date.now() - processStartTime) / 1000);
      const m = String(Math.floor(sec / 60)).padStart(2, '0');
      const s = String(sec % 60).padStart(2, '0');
      processTimer.textContent = `${m}:${s}`;
    }, 500);
    return;
  }

  if (typeof MediaRecorder === 'undefined') {
    statusText.textContent = 'Perangkat/browser ini tidak mendukung pemrosesan MediaRecorder.';
    return;
  }

  const canvasStream = canvas.captureStream(30);
  const videoTrack = canvasStream.getVideoTracks()[0];

  if (mediaMode === 'gallery-video') {
    sourceVideo.currentTime = 0;
    sourceVideo.muted = false;
    sourceVideo.play().catch(() => {});
  }
  const hasAudio = await attachAudioToCanvasStream(canvasStream);

  const mimeType = getSupportedVideoMimeType();
  recordedChunks = [];

  try {
    mediaRecorder = mimeType
      ? new MediaRecorder(canvasStream, { mimeType })
      : new MediaRecorder(canvasStream);
  } catch (err) {
    cleanupRecordingAudio();
    statusText.textContent = 'Gagal memulai pemrosesan video: ' + err.message;
    return;
  }

  mediaRecorder.ondataavailable = (e) => {
    if (e.data && e.data.size > 0) recordedChunks.push(e.data);
  };

  mediaRecorder.onstop = () => {
    if (frameRequestTimer) {
      clearInterval(frameRequestTimer);
      frameRequestTimer = null;
    }
    cleanupRecordingAudio();
    const finalType = mediaRecorder.mimeType || mimeType || 'video/webm';
    const ext = finalType.includes('mp4') ? 'mp4' : 'webm';
    const blob = new Blob(recordedChunks, { type: finalType });
    if (!blob.size) {
      statusText.textContent = 'Data video kosong.';
      return;
    }
    const filename = `Timestamp_Video_${Date.now()}.${ext}`;
    const label = 'Video ber-timestamp selesai diproses';
    lastExport = { blob, filename, label };
    btnDownloadResult.disabled = false;
    triggerFileDownload(blob, filename, label);
  };

  mediaRecorder.start(1000);
  isProcessingVideo = true;
  processStartTime = Date.now();
  processTimer.classList.remove('hidden');
  document.getElementById('btnProcessVideo').textContent = 'Selesai & Unduh';
  statusText.textContent = hasAudio
    ? 'Sedang memproses video + suara mikrofon...'
    : 'Sedang memproses video...';

  if (videoTrack && typeof videoTrack.requestFrame === 'function') {
    frameRequestTimer = setInterval(() => {
      if (isProcessingVideo && videoTrack.readyState === 'live') {
        try {
          videoTrack.requestFrame();
        } catch (_) {}
      }
    }, 66);
  }

  processInterval = setInterval(() => {
    const sec = Math.floor((Date.now() - processStartTime) / 1000);
    const m = String(Math.floor(sec / 60)).padStart(2, '0');
    const s = String(sec % 60).padStart(2, '0');
    processTimer.textContent = `${m}:${s}`;
  }, 500);
}

function stopVideoProcessing() {
  if (frameRequestTimer) {
    clearInterval(frameRequestTimer);
    frameRequestTimer = null;
  }
  if (nativeVideoActive) {
    nativeVideoActive = false;
    if (window.NativeBridge && typeof window.NativeBridge.stopNativeVideoRecord === 'function') {
      try {
        window.NativeBridge.stopNativeVideoRecord(true);
      } catch (_) {}
    }
  } else if (mediaRecorder && isProcessingVideo) {
    mediaRecorder.stop();
  }
  isProcessingVideo = false;
  clearInterval(processInterval);
  processTimer.classList.add('hidden');
  document.getElementById('btnProcessVideo').textContent = 'Proses Video';
}

init();
    
