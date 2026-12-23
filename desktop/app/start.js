'use strict';
Offline.load().then(() => {
  if (S.token) { if (S.eq) addEventListener('pointerdown', () => Music.eq(S.eq), {once: true}); Music.restore(); }
  route();
  setTimeout(() => Update.check(), 5000);
});
