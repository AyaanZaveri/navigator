import { useNavigation } from 'expo-router';
import { useEffect, useState } from 'react';
import { Platform } from 'react-native';
import { createDeferredScreenFocus, SOURCE_BLUR_GRACE_MS } from './deferred-screen-focus';

/** Unlike useIsFocused, this does not subscribe the entire source render tree
 * to the immediate focus context update during a native stack transition. */
export function useDeferredScreenFocus() {
  const navigation = useNavigation();
  const [focused, setFocused] = useState(() => navigation.isFocused());
  useEffect(() => {
    const controller = createDeferredScreenFocus((callback, delay) => {
      const timer = setTimeout(callback, delay);
      return () => clearTimeout(timer);
    }, setFocused, Platform.OS === 'web' ? 0 : SOURCE_BLUR_GRACE_MS);
    const focus = navigation.addListener('focus', controller.focus);
    const blur = navigation.addListener('blur', controller.blur);
    // Catch a focus change between render and subscription.
    if (navigation.isFocused()) controller.focus();
    else controller.blur();
    return () => { focus(); blur(); controller.dispose(); };
  }, [navigation]);
  return focused;
}
