export interface FileInfo {
  id: string;
  name: string;
  mime: string;
  size: number;
  width: number | null;
  height: number | null;
  duration: number | null;
  thumbhash: string | null;
  has_thumb: boolean;
  /** Decrypts the file and its thumbnail. */
  key: string;
}

export interface Preview {
  title: string;
  description: string;
}

/** A message as the server has it. */
export interface WireMessage {
  id: string;
  /** The encrypted `body`, `files` and `preview`. Null when deleted. */
  data: string | null;
  created_at: number;
  edited_at: number | null;
  deleted: boolean;
  seq: number;
}

export interface Message {
  id: string;
  body: string;
  created_at: number;
  edited_at: number | null;
  deleted: boolean;
  /** The account's change number. Absent while the message only exists on this device. */
  seq?: number;
  files: FileInfo[];
  /** Only when the body is a single link. The title is empty until a device that can open pages adds it. */
  preview?: Preview | null;
}

/** A change waiting to reach the server. */
export interface Op {
  /** Position in the queue. */
  n: number;
  kind: "create" | "edit" | "delete";
  id: string;
  body: string;
  files: FileInfo[];
  /** Text never waits behind a large upload: each lane is sent in order, independently. */
  lane: "text" | "upload";
  created_at: number;
  /** Set when the server refused it for good. The user decides what happens next. */
  error?: string;
}

export interface Me {
  id: number;
  name: string;
  is_admin: boolean;
  thread_id: number;
}
