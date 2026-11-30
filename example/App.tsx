import { Feather } from '@expo/vector-icons';
import { NumericText } from 'expo-content-transition';
import { useFonts } from 'expo-font';
import * as React from 'react';
import { Platform, Pressable, StatusBar, StyleSheet, Text, View } from 'react-native';

const FONT = {
  medium: 'SFRounded-Medium',
  bold: 'SFRounded-Bold',
};

const STEP = 25;
const WORDS = ['Hello', 'Bonjour', 'Hola', 'Ciao', 'Hallo', 'Olá'];

function formatCurrency(amount: number) {
  return `$${Math.round(amount)
    .toString()
    .replace(/\B(?=(\d{3})+(?!\d))/g, ',')}`;
}

function IconButton({
  name,
  disabled,
  onPress,
}: {
  name: React.ComponentProps<typeof Feather>['name'];
  disabled?: boolean;
  onPress: () => void;
}) {
  return (
    <Pressable
      onPress={onPress}
      disabled={disabled}
      hitSlop={10}
      style={({ pressed }) => [
        styles.button,
        pressed && styles.pressed,
        disabled && styles.disabled,
      ]}>
      <Feather name={name} size={20} color="#111" />
    </Pressable>
  );
}

function Section({ label, children }: { label: string; children: React.ReactNode }) {
  return (
    <View style={styles.section}>
      <Text style={styles.label}>{label}</Text>
      {children}
    </View>
  );
}

export default function App() {
  const [loaded] = useFonts({
    [FONT.medium]: require('./assets/sf-rounded-medium.otf'),
    [FONT.bold]: require('./assets/sf-rounded-bold.otf'),
  });

  const [amount, setAmount] = React.useState(1240);
  const [word, setWord] = React.useState(0);

  if (!loaded) return <View style={styles.screen} />;

  return (
    <View style={styles.screen}>
      <StatusBar barStyle="dark-content" />

      <Section label="Number">
        <NumericText
          value={formatCurrency(amount)}
          fontSize={56}
          fontFamily={FONT.bold}
          color="#111"
          blurIntensity={3}
          mode="custom"
          monospacedDigits
          alignment="center"
          style={styles.value}
        />
        <View style={styles.controls}>
          <IconButton
            name="minus"
            disabled={amount <= 0}
            onPress={() => setAmount((a) => Math.max(0, a - STEP))}
          />
          <IconButton name="plus" onPress={() => setAmount((a) => a + STEP)} />
        </View>
      </Section>

      <Section label="Number · native">
        <NumericText
          mode="native"
          value={formatCurrency(amount)}
          fontSize={56}
          fontFamily={FONT.bold}
          color="#111"
          monospacedDigits
          alignment="center"
          style={styles.value}
        />
      </Section>

      <Section label="Text">
        <NumericText
          value={WORDS[word]!}
          fontSize={40}
          mode={Platform.OS === 'ios' ? 'native' : 'custom'}
          fontFamily={FONT.bold}
          color="#111"
          blur={true}
          direction="down"
          travel={0.35}
          blurIntensity={2}
          style={styles.value}
        />
        <View style={styles.controls}>
          <IconButton name="rotate-cw" onPress={() => setWord((w) => (w + 1) % WORDS.length)} />
        </View>
      </Section>
    </View>
  );
}

const styles = StyleSheet.create({
  screen: {
    flex: 1,
    backgroundColor: '#fff',
    alignItems: 'center',
    justifyContent: 'center',
    paddingHorizontal: 24,
    gap: 56,
  },
  section: { alignSelf: 'center', alignItems: 'center', gap: 16 },
  label: {
    fontFamily: FONT.medium,
    fontSize: 13,
    color: '#8E8E93',
    textTransform: 'uppercase',
    letterSpacing: 0.6,
  },
  value: { alignSelf: 'center' },
  controls: { flexDirection: 'row', justifyContent: 'center', gap: 16 },
  button: {
    width: 52,
    height: 52,
    borderRadius: 26,
    backgroundColor: '#F2F2F7',
    alignItems: 'center',
    justifyContent: 'center',
  },
  pressed: { opacity: 0.6, transform: [{ scale: 0.94 }] },
  disabled: { opacity: 0.3 },
});
