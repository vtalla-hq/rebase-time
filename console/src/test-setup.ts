import '@testing-library/jest-dom/vitest'
import { cleanup } from '@testing-library/react'
import { afterEach } from 'vitest'

// jsdom may lack modal dialogs. This is enough to open and close one; Playwright tests the real thing.
HTMLDialogElement.prototype.showModal ??= function (this: HTMLDialogElement) {
  this.open = true
}

afterEach(() => {
  cleanup()
  window.location.hash = ''
  localStorage.clear()
  sessionStorage.clear()
})
