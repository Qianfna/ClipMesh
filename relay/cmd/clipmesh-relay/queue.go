package main

import "time"

// All helpers run under s.mu. Account-scoped keys prevent device ID collisions.
func (s *server) dropQueueLocked(key string) {
	for _, item := range s.queues[key] {
		s.queuedBytes -= int64(len(item.data))
		s.queuedCount--
	}
	delete(s.queues, key)
}

func (s *server) dropOldestLocked(key string) {
	queue := s.queues[key]
	if len(queue) == 0 {
		return
	}
	s.queuedBytes -= int64(len(queue[0].data))
	s.queuedCount--
	// Clear the vacated slot so backing arrays cannot retain expired ciphertexts.
	copy(queue, queue[1:])
	queue[len(queue)-1] = queued{}
	queue = queue[:len(queue)-1]
	if len(queue) == 0 {
		delete(s.queues, key)
	} else {
		s.queues[key] = queue
	}
}

func (s *server) expireQueuesLocked(now time.Time) {
	for key, queue := range s.queues {
		kept := 0
		for _, item := range queue {
			if item.expires.After(now) {
				queue[kept] = item
				kept++
			} else {
				s.queuedBytes -= int64(len(item.data))
				s.queuedCount--
			}
		}
		clear(queue[kept:])
		if kept == 0 {
			delete(s.queues, key)
		} else {
			s.queues[key] = queue[:kept]
		}
	}
}

func (s *server) enqueueLocked(key string, item queued) {
	if len(item.data) > maxQueueBytes || !item.expires.After(time.Now()) {
		return
	}
	bytes := len(item.data)
	for _, q := range s.queues[key] {
		bytes += len(q.data)
	}
	for len(s.queues[key]) >= maxQueueCount || bytes > maxQueueBytes {
		bytes -= len(s.queues[key][0].data)
		s.dropOldestLocked(key)
	}
	for s.queuedBytes+int64(len(item.data)) > maxTotalQueueBytes || s.queuedCount >= maxTotalQueueCount {
		var oldest string
		var expires time.Time
		for candidate, queue := range s.queues {
			if len(queue) > 0 && (expires.IsZero() || queue[0].expires.Before(expires)) {
				oldest, expires = candidate, queue[0].expires
			}
		}
		if expires.IsZero() {
			break
		}
		s.dropOldestLocked(oldest)
	}
	s.queues[key] = append(s.queues[key], item)
	s.queuedBytes += int64(len(item.data))
	s.queuedCount++
}
