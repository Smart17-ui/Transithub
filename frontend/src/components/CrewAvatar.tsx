import { useEffect, useState } from 'react'
import { Avatar, Button, FileButton, Group, Stack, Text } from '@mantine/core'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { IconCamera, IconTrash } from '@tabler/icons-react'
import { api } from '../api/client'
import { ApiError } from './common'

/**
 * Crew photos (Release 4 step 3): a driver's or conductor's picture, or their initials when
 * there is none. The list of who has a photo is fetched once and shared; each picture is
 * fetched with the user's token and kept until it changes.
 */
export function useCrewPhotos(token: string) {
  const stamps = useQuery({ queryKey: ['crew-photos'], queryFn: () => api.crewPhotos(token), staleTime: 60_000 })
  return new Map((stamps.data ?? []).map((s) => [s.personId, s.updatedAt]))
}

function useObjectUrl(blob: Blob | undefined) {
  const [url, setUrl] = useState<string | undefined>()
  useEffect(() => {
    if (!blob) { setUrl(undefined); return }
    const next = URL.createObjectURL(blob)
    setUrl(next)
    return () => URL.revokeObjectURL(next)
  }, [blob])
  return url
}

export function CrewAvatar({ token, personId, name, size = 32 }: {
  token: string; personId: string | null | undefined; name: string | null | undefined; size?: number | 'sm' | 'md' | 'lg' | 'xl'
}) {
  const stamps = useCrewPhotos(token)
  const stamp = personId ? stamps.get(personId) : undefined
  const photo = useQuery({
    queryKey: ['crew-photo', personId, stamp],
    queryFn: () => api.crewPhoto(token, personId!, stamp!),
    enabled: !!personId && !!stamp, staleTime: Infinity, gcTime: 30 * 60_000,
  })
  const url = useObjectUrl(stamp ? photo.data : undefined)
  return <Avatar src={url} name={name ?? undefined} color="initials" size={size} radius="xl" alt={name ? `Photo of ${name}` : undefined} />
}

/** Makes a phone photo small enough to send: at most 640 pixels across, as a JPEG. */
async function shrink(file: File): Promise<Blob> {
  try {
    const bitmap = await createImageBitmap(file)
    const scale = Math.min(1, 640 / Math.max(bitmap.width, bitmap.height))
    const canvas = document.createElement('canvas')
    canvas.width = Math.round(bitmap.width * scale)
    canvas.height = Math.round(bitmap.height * scale)
    canvas.getContext('2d')!.drawImage(bitmap, 0, 0, canvas.width, canvas.height)
    const blob = await new Promise<Blob | null>((done) => canvas.toBlob(done, 'image/jpeg', 0.86))
    return blob ?? file
  } catch {
    return file   // the server checks it and says what's wrong
  }
}

/** The photo with buttons to change or remove it, for whoever manages trips. */
export function CrewPhotoEditor({ token, personId, name }: { token: string; personId: string; name: string }) {
  const qc = useQueryClient()
  const has = useCrewPhotos(token).has(personId)
  const done = () => qc.invalidateQueries({ queryKey: ['crew-photos'] })
  const upload = useMutation({ mutationFn: async (file: File) => api.setCrewPhoto(token, personId, await shrink(file)), onSuccess: done })
  const remove = useMutation({ mutationFn: () => api.removeCrewPhoto(token, personId), onSuccess: done })
  return (
    <Stack gap={8}>
      <Group gap="md" wrap="nowrap">
        <CrewAvatar token={token} personId={personId} name={name} size={72} />
        <Stack gap={6}>
          <Group gap="xs">
            <FileButton accept="image/jpeg,image/png" onChange={(f) => f && upload.mutate(f)}>
              {(props) => <Button {...props} size="xs" variant="light" leftSection={<IconCamera size={14} />} loading={upload.isPending}>
                {has ? 'Change photo' : 'Add a photo'}</Button>}
            </FileButton>
            {has && <Button size="xs" variant="subtle" color="red" leftSection={<IconTrash size={14} />} loading={remove.isPending}
              onClick={() => remove.mutate()}>Remove</Button>}
          </Group>
          <Text size="xs" c="dimmed">A clear photo of the face, JPEG or PNG.</Text>
        </Stack>
      </Group>
      {(upload.error ?? remove.error) && <ApiError error={(upload.error ?? remove.error)!} />}
    </Stack>
  )
}
