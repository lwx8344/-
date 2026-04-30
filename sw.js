const CACHE_NAME = 'road-trip-v1';
const STATIC_CACHE = 'static-v1';
const TILE_CACHE = 'tiles-v1';

// 静态资源列表
const STATIC_URLS = [
  './',
  './路线图.html',
  './manifest.json',
  './icon-192.png',
  './icon-512.png',
  'https://unpkg.com/leaflet@1.9.4/dist/leaflet.css',
  'https://unpkg.com/leaflet@1.9.4/dist/leaflet.js'
];

// 安装事件 - 缓存静态资源
self.addEventListener('install', function(event) {
  event.waitUntil(
    caches.open(STATIC_CACHE).then(function(cache) {
      return cache.addAll(STATIC_URLS);
    }).then(function() {
      return self.skipWaiting();
    })
  );
});

// 激活事件 - 清理旧缓存
self.addEventListener('activate', function(event) {
  event.waitUntil(
    caches.keys().then(function(keys) {
      return Promise.all(
        keys.filter(function(key) {
          return key !== STATIC_CACHE && key !== TILE_CACHE;
        }).map(function(key) {
          return caches.delete(key);
        })
      );
    }).then(function() {
      return self.clients.claim();
    })
  );
});

// 请求拦截
self.addEventListener('fetch', function(event) {
  const url = new URL(event.request.url);

  // 地图瓦片请求 - network-first 策略
  if (url.hostname.includes('webrd') ||
      url.hostname.includes('amap') ||
      url.hostname.includes('autonavi') ||
      url.pathname.includes('/tile/')) {
    event.respondWith(
      caches.open(TILE_CACHE).then(function(cache) {
        return fetch(event.request).then(function(response) {
          if (response && response.status === 200) {
            cache.put(event.request, response.clone());
          }
          return response;
        }).catch(function() {
          return cache.match(event.request);
        });
      })
    );
    return;
  }

  // 静态资源 - cache-first 策略
  event.respondWith(
    caches.match(event.request).then(function(response) {
      if (response) {
        return response;
      }
      return fetch(event.request).then(function(response) {
        if (response && response.status === 200) {
          const responseClone = response.clone();
          caches.open(STATIC_CACHE).then(function(cache) {
            cache.put(event.request, responseClone);
          });
        }
        return response;
      }).catch(function() {
        // 离线回退
        if (event.request.destination === 'document') {
          return caches.match('./路线图.html');
        }
      });
    })
  );
});
